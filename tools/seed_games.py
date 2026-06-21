#!/usr/bin/env python3
"""Seed famous finished games into the chess DB so their analytics can be viewed.

Companion to the frontend generator `tool/seed_games.dart` (playchess2earn-front):
that script turns famous games' SAN move lists into per-ply data via dartchess
and writes /tmp/seed_games.json; this script reads that JSON and inserts, per
game: users (players), a lobby row, a FINISHED games row, a game_rounds row,
per-ply moves rows and per-ply position_evaluations rows (the FENs the analysis
deep-pass re-evaluates).

Idempotent: game ids are derived from the title, and existing rows for those ids
are cleared first.

Usage:
    dart run tool/seed_games.dart > /tmp/seed_games.json   # in the frontend repo
    SEED_DB_DSN="host=localhost port=5432 dbname=chess user=postgres password=postgres" \
        python3 tools/seed_games.py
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

# The backend's GameStatus enum has no RESIGN — resignations are GIVE_UP.
STATUS_MAP = {"RESIGN": "GIVE_UP"}

with open(SEED_JSON) as f:
    games = json.load(f)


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

    results = []

    for g in games:
        gid = game_id(g["title"])
        plies = g["plies"]
        n = len(plies)
        full_moves = n // 2 + 1
        status = STATUS_MAP.get(g["status"], g["status"])
        winner = g["winner"]
        white_score = 1 if winner == "WHITE" else 0
        black_score = 1 if winner == "BLACK" else 0

        white_id = upsert_user(g["white"], g["whiteRating"])
        black_id = upsert_user(g["black"], g["blackRating"])

        # Clear any prior seed of this game (reverse FK order).
        cur.execute("DELETE FROM position_evaluations WHERE game_id = %s", (gid,))
        cur.execute("DELETE FROM moves WHERE game_id = %s", (gid,))
        cur.execute("DELETE FROM game_rounds WHERE game_id = %s", (gid,))
        cur.execute("DELETE FROM games WHERE id = %s", (gid,))
        cur.execute("DELETE FROM lobby WHERE id = %s", (gid,))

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
            (gid, g["white"], white_id, white_id, black_id),
        )

        cur.execute(
            """
            INSERT INTO games (id, created_at, updated_at, status, winner_side,
                               current_round_number, full_moves, half_moves,
                               white_player_nickname, black_player_nickname,
                               white_player_score, black_player_score,
                               white_player_time, black_player_time,
                               rematch_offered, times_played, fen, sans)
            VALUES (%s, now(), now(), %s, %s, 1, %s, %s, %s, %s, %s, %s, 0, 0,
                    false, 1, %s, NULL)
            """,
            (gid, status, winner, full_moves, n, g["white"], g["black"],
             white_score, black_score, g["finalFen"]),
        )

        cur.execute(
            """
            INSERT INTO game_rounds (game_id, number, created_at, updated_at,
                                     status, winner_side, fen, full_moves,
                                     half_moves, white_player_time,
                                     black_player_time, ended_at)
            VALUES (%s, 1, now(), now(), %s, %s, %s, %s, %s, 0, 0, now())
            """,
            (gid, status, winner, g["finalFen"], full_moves, n),
        )

        for p in plies:
            cur.execute(
                """
                INSERT INTO moves (game_id, round_number, number, created_at,
                                   updated_at, side, piece, from_square,
                                   to_square, uci, san, time, white_player_time,
                                   black_player_time)
                VALUES (%s, 1, %s, now(), now(), %s, %s, %s, %s, %s, %s, %s, 0, 0)
                """,
                (gid, p["n"], p["side"], p["piece"], p["from"], p["to"],
                 p["uci"], p["san"], MOVE_TIME_BASE + p["n"] * 2000),
            )
            cur.execute(
                """
                INSERT INTO position_evaluations (game_id, round_number,
                                                  move_number, fen, variant,
                                                  engine, movetime_ms,
                                                  created_at, updated_at)
                VALUES (%s, 1, %s, %s, 'CLASSIC', 'seed', 0, now(), now())
                """,
                (gid, p["n"], p["fen"]),
            )

        results.append((gid, g["title"], n))

    conn.commit()

print("Seeded games:")
for gid, title, n in results:
    print(f"  {gid}  ({n} plies)  {title}")
