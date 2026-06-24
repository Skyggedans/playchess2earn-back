#!/usr/bin/env python3
"""Seed in-progress games + players for the authenticated player load test
(loadtest/players.js).

Emits SQL on stdout; pipe it into psql. For each of K games it creates two users
(with the USER role and a known bcrypt password so k6 can log in), a lobby, a
PROGRESS game at the start position, and its round-1 row. The round row is
required — `moves` has an FK to game_rounds(game_id, round_number).

  python3 loadtest/seed_games.py 100 | docker exec -i <pg> psql -U postgres -d chess

Players log in as lgw{i}@load.local / lgb{i}@load.local (password below) and the
game ids are lg000001..lg{K}. Re-run players.js against a fresh seed (or reset:
DELETE FROM moves; UPDATE games/game_rounds back to half_moves=0, current_side
WHITE; and FLUSHALL redis to drop the cached board) — replaying the opening only
works from the start position.
"""
import sys

# bcrypt hash of "loadtest" (BCryptPasswordEncoder, strength 10) — matches PASSWORD in players.js.
PASSWORD_HASH = "$2a$10$p7GYr.9lnYtLlThpdduUP.KYBdj5VkNCx8VM8Dyt9ksZ0k1uuU0aG"
START_FEN = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1"
BASE_UID = 500_000

K = int(sys.argv[1]) if len(sys.argv) > 1 else 100

print("BEGIN;")
uid = BASE_UID
for i in range(1, K + 1):
    w, b = uid, uid + 1
    uid += 2
    gid = f"lg{i:06d}"
    wn, bn = f"lgw{i}", f"lgb{i}"
    we, be = f"lgw{i}@load.local", f"lgb{i}@load.local"

    print(
        "INSERT INTO users (id,nickname,email,password,rating,enabled,provider,created_at,updated_at) VALUES "
        f"({w},'{wn}','{we}','{PASSWORD_HASH}',1500,true,'LOCAL',now(),now()),"
        f"({b},'{bn}','{be}','{PASSWORD_HASH}',1500,true,'LOCAL',now(),now());"
    )
    print(f"INSERT INTO user_roles (user_id,roles) VALUES ({w},'USER'),({b},'USER');")
    print(
        "INSERT INTO lobby (id,created_at,updated_at,bet,commission,creator_nickname,recordable,side,status,"
        "time,time_increment,time_limit,type,variant,rating_range_min,rating_range_max,creator_id,white_player_id,black_player_id) VALUES "
        f"('{gid}',now(),now(),0,0,'{wn}',false,'WHITE','ACCEPTED',600000,0,'LIMITED','PUBLIC','CLASSIC',0,4000,{w},{w},{b});"
    )
    print(
        "INSERT INTO games (id,created_at,updated_at,status,winner_side,current_side,time_limit,current_round_number,"
        "full_moves,half_moves,white_player_nickname,black_player_nickname,white_player_score,black_player_score,"
        "white_player_time,black_player_time,rematch_offered,fen,sans) VALUES "
        f"('{gid}',now(),now(),'PROGRESS',NULL,'WHITE','LIMITED',1,1,0,'{wn}','{bn}',0,0,600000,600000,false,'{START_FEN}',NULL);"
    )
    print(
        "INSERT INTO game_rounds (game_id,number,created_at,updated_at,status,winner_side,fen,full_moves,half_moves,"
        f"white_player_time,black_player_time,ended_at) VALUES ('{gid}',1,now(),now(),'PROGRESS',NULL,'{START_FEN}',1,0,600000,600000,NULL);"
    )
print("COMMIT;")
