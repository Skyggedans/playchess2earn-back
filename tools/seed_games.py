#!/usr/bin/env python3
"""Seed famous finished games (and rematch matches) into the chess DB so their
analytics can be viewed.

Companion to the frontend generator `tool/seed_games.dart` (playchess2earn-front):
that script turns famous games' SAN move lists into per-ply data via dartchess
and writes /tmp/seed_games.json; this script reads that JSON and inserts, per
game/round: users (players), a lobby row, a FINISHED games row, a game_rounds
row, per-ply moves rows and per-ply position_evaluations rows (the FENs the
analysis deep-pass re-evaluates).

Each game in the JSON is seeded as a single-round game. `MATCHES` additionally
seeds multi-round rematch series (same two players, one listed game per round)
so the round-history dropdown + per-round analysis can be demoed.

Idempotent: game ids are derived from the title, and existing rows for those ids
are cleared first.

Usage:
    dart run tool/seed_games.dart > /tmp/seed_games.json   # in the frontend repo
    SEED_DB_DSN="host=localhost port=5432 dbname=chess user=postgres password=postgres" \
        python3 tools/seed_games.py

Writes Postgres directly, bypassing the app's Redis cache — after (re-)seeding,
evict the games cache so stale DTOs aren't served:
    docker exec <redis> redis-cli --scan --pattern 'games_cache*' | xargs -r redis-cli del
"""
import hashlib
import json
import os

import psycopg

DSN = os.environ.get(
    "SEED_DB_DSN",
    "host=localhost port=5432 dbname=chess user=postgres password=postgres",
)
SEED_JSON = os.environ.get("SEED_JSON", "/tmp/seed_games.json")
MOVE_TIME_BASE = 1_700_000_000_000  # synthetic per-move timestamps (ms)

# Rematch matches: each plays the listed games (referenced by their JSON title)
# as consecutive rounds, with the same two players throughout. The per-round
# winner comes from the referenced game; the match score is cumulative.
MATCHES = [
    {
        "title": "Demo Rematch — Kasparov vs Topalov",
        "white": "Garry Kasparov",
        "black": "Veselin Topalov",
        "whiteRating": 2812,
        "blackRating": 2700,
        "rounds": [
            "Morphy vs Allies — Paris Opera, 1858",
            'Byrne vs Fischer — "Game of the Century", New York 1956',
        ],
    },
]

with open(SEED_JSON) as f:
    games = json.load(f)

games_by_title = {g["title"]: g for g in games}


def game_id(title: str) -> str:
    return hashlib.md5(title.encode()).hexdigest()[:8]


with psycopg.connect(DSN, autocommit=False) as conn:
    cur = conn.cursor()

    # User ids above the app's current range so explicit inserts don't collide.
    cur.execute("SELECT COALESCE(MAX(id), 0) FROM users")
    next_user_id = max(cur.fetchone()[0] + 1, 900_001)

    def upsert_user(nickname: str, rating: int) -> int:
        global next_user_id
        email = nickname.lower().replace(" ", ".").replace("'", "") + "@seed.local"
        cur.execute(
            """
            INSERT INTO users (id, nickname, email, rating, enabled, provider,
                               created_at, updated_at)
            VALUES (%s, %s, %s, %s, true, 'LOCAL', now(), now())
            ON CONFLICT (nickname) DO UPDATE SET rating = EXCLUDED.rating,
                                                 updated_at = now()
            RETURNING id
            """,
            (next_user_id, nickname, email, rating),
        )
        uid = cur.fetchone()[0]
        if uid == next_user_id:
            next_user_id += 1
        return uid

    def seed_game(gid, white, black, white_rating, black_rating, rounds):
        """Seed one game made of `rounds` (each a game-dict with status / winner /
        finalFen / plies). A single-element list is a normal game; more rounds is
        a rematch series."""
        white_id = upsert_user(white, white_rating)
        black_id = upsert_user(black, black_rating)

        # Clear any prior seed of this id (reverse FK order).
        cur.execute("DELETE FROM position_evaluations WHERE game_id = %s", (gid,))
        cur.execute("DELETE FROM moves WHERE game_id = %s", (gid,))
        cur.execute("DELETE FROM game_rounds WHERE game_id = %s", (gid,))
        cur.execute("DELETE FROM games WHERE id = %s", (gid,))
        cur.execute("DELETE FROM lobby WHERE id = %s", (gid,))

        white_score = sum(1 for r in rounds if r["winner"] == "WHITE")
        black_score = sum(1 for r in rounds if r["winner"] == "BLACK")
        last = rounds[-1]
        last_n = len(last["plies"])

        cur.execute(
            """
            INSERT INTO lobby (id, created_at, updated_at, bet, commission,
                               creator_nickname, recordable, side, status, time,
                               time_increment, time_limit, type, variant,
                               rating_range_min, rating_range_max,
                               creator_id, white_player_id, black_player_id)
            VALUES (%s, now(), now(), 0, 0, %s, false, 'WHITE', 'ACCEPTED', 0, 0,
                    'UNLIMITED', 'PUBLIC', 'CLASSIC', 0, 4000, %s, %s, %s)
            """,
            (gid, white, white_id, white_id, black_id),
        )

        cur.execute(
            """
            INSERT INTO games (id, created_at, updated_at, status, winner_side,
                               current_round_number, full_moves, half_moves,
                               white_player_nickname, black_player_nickname,
                               white_player_score, black_player_score,
                               white_player_time, black_player_time,
                               rematch_offered, times_played, fen, sans)
            VALUES (%s, now(), now(), %s, %s, %s, %s, %s, %s, %s, %s, %s, 0, 0,
                    false, 1, %s, NULL)
            """,
            (gid, last["status"], last["winner"], len(rounds), last_n // 2 + 1,
             last_n, white, black, white_score, black_score, last["finalFen"]),
        )

        for round_number, g in enumerate(rounds, start=1):
            plies = g["plies"]
            n = len(plies)

            cur.execute(
                """
                INSERT INTO game_rounds (game_id, number, created_at, updated_at,
                                         status, winner_side, fen, full_moves,
                                         half_moves, white_player_time,
                                         black_player_time, ended_at)
                VALUES (%s, %s, now(), now(), %s, %s, %s, %s, %s, 0, 0, now())
                """,
                (gid, round_number, g["status"], g["winner"], g["finalFen"],
                 n // 2 + 1, n),
            )

            for p in plies:
                cur.execute(
                    """
                    INSERT INTO moves (game_id, round_number, number, created_at,
                                       updated_at, side, piece, from_square,
                                       to_square, uci, san, time, white_player_time,
                                       black_player_time)
                    VALUES (%s, %s, %s, now(), now(), %s, %s, %s, %s, %s, %s, %s, 0, 0)
                    """,
                    (gid, round_number, p["n"], p["side"], p["piece"], p["from"],
                     p["to"], p["uci"], p["san"], MOVE_TIME_BASE + p["n"] * 2000),
                )
                cur.execute(
                    """
                    INSERT INTO position_evaluations (game_id, round_number,
                                                      move_number, fen, variant,
                                                      engine, movetime_ms,
                                                      created_at, updated_at)
                    VALUES (%s, %s, %s, %s, 'CLASSIC', 'seed', 0, now(), now())
                    """,
                    (gid, round_number, p["n"], p["fen"]),
                )

    results = []

    for g in games:
        gid = game_id(g["title"])
        seed_game(gid, g["white"], g["black"], g["whiteRating"], g["blackRating"], [g])
        results.append((gid, 1, g["title"]))

    for match in MATCHES:
        gid = game_id(match["title"])
        rounds = [games_by_title[title] for title in match["rounds"]]
        seed_game(
            gid, match["white"], match["black"],
            match["whiteRating"], match["blackRating"], rounds,
        )
        results.append((gid, len(rounds), match["title"]))

    conn.commit()

print("Seeded:")
for gid, round_count, title in results:
    label = "round" if round_count == 1 else "rounds"
    print(f"  {gid}  ({round_count} {label})  {title}")
