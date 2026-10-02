-- Who sat white and who sat black in every round, and the two columns the
-- fair-play changes that ship with it need (EG-501, EG-445, EG-489).
--
-- Until now a round had no players of its own: whoever played white in it was
-- read from the lobby or from the game's current nicknames, which holds only
-- while the colours of a series never change. Every rematch swaps them now, so
-- each round keeps its own seats, written when its row is created and never
-- changed. Backfilled for every existing round from its lobby and its games
-- row: before this release the colours of a series never changed, so the seats
-- the game has are the seats every one of its rounds was played in. A round
-- already seated -- a row a newer build wrote -- is left as it is.
--
-- game_rounds.annulled_by_case_id: the fair-play case whose guilty verdict took
-- the round out of the series score and the head-to-head record (EG-445). Keyed
-- by the case, so an overturned verdict lifts exactly its own mark.
-- tribunal_cases.round_number: the round a case is about (EG-489).
-- fairplay_refunds.round_number: the round a refund repaid (EG-489).
--
-- The types are the ones Hibernate derives (BIGINT, VARCHAR(255), INTEGER), so
-- ddl-auto has nothing to alter. Each table is guarded like V123: on a fresh
-- database Hibernate creates them after Flyway, already carrying the columns.
DO $$
BEGIN
    IF to_regclass('public.game_rounds') IS NOT NULL THEN
        ALTER TABLE game_rounds ADD COLUMN IF NOT EXISTS white_player_id BIGINT;
        ALTER TABLE game_rounds ADD COLUMN IF NOT EXISTS black_player_id BIGINT;
        ALTER TABLE game_rounds ADD COLUMN IF NOT EXISTS white_player_nickname VARCHAR(255);
        ALTER TABLE game_rounds ADD COLUMN IF NOT EXISTS black_player_nickname VARCHAR(255);
        ALTER TABLE game_rounds ADD COLUMN IF NOT EXISTS annulled_by_case_id BIGINT;

        IF to_regclass('public.games') IS NOT NULL AND to_regclass('public.lobby') IS NOT NULL THEN
            UPDATE game_rounds r
            SET white_player_id       = l.white_player_id,
                black_player_id       = l.black_player_id,
                white_player_nickname = g.white_player_nickname,
                black_player_nickname = g.black_player_nickname
            FROM games g
            JOIN lobby l ON l.id = g.id
            WHERE r.game_id = g.id
              AND r.white_player_id IS NULL
              AND r.black_player_id IS NULL
              AND r.white_player_nickname IS NULL
              AND r.black_player_nickname IS NULL;
        END IF;
    END IF;

    IF to_regclass('public.tribunal_cases') IS NOT NULL THEN
        ALTER TABLE tribunal_cases ADD COLUMN IF NOT EXISTS round_number INTEGER;
    END IF;

    IF to_regclass('public.fairplay_refunds') IS NOT NULL THEN
        ALTER TABLE fairplay_refunds ADD COLUMN IF NOT EXISTS round_number INTEGER;
    END IF;
END $$;
