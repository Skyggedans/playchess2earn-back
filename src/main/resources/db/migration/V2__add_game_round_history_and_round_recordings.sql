-- Upgrade existing Hibernate-managed tables. On a fresh database these tables
-- are created later by Hibernate (ddl-auto=update), so each block is guarded.
DO $$
BEGIN
    IF to_regclass('public.games') IS NOT NULL THEN
        ALTER TABLE games ADD COLUMN IF NOT EXISTS current_round_number INTEGER NOT NULL DEFAULT 1;

        CREATE TABLE IF NOT EXISTS game_rounds (
            game_id VARCHAR(255) NOT NULL REFERENCES games(id),
            number INTEGER NOT NULL,
            fen TEXT,
            sans TEXT,
            half_moves INTEGER NOT NULL DEFAULT 0,
            full_moves INTEGER NOT NULL DEFAULT 0,
            white_player_time INTEGER NOT NULL DEFAULT 0,
            black_player_time INTEGER NOT NULL DEFAULT 0,
            status VARCHAR(255) NOT NULL,
            current_side VARCHAR(255),
            winner_side VARCHAR(255),
            recording_started_at TIMESTAMP WITH TIME ZONE,
            ended_at TIMESTAMP WITH TIME ZONE,
            created_at TIMESTAMP,
            updated_at TIMESTAMP,
            PRIMARY KEY (game_id, number)
        );

        INSERT INTO game_rounds (
            game_id, number, fen, sans, half_moves, full_moves,
            white_player_time, black_player_time, status, current_side,
            winner_side, created_at, updated_at
        )
        SELECT
            id, 1, fen, sans, half_moves, full_moves,
            white_player_time, black_player_time, status, current_side,
            winner_side, created_at, updated_at
        FROM games
        ON CONFLICT (game_id, number) DO NOTHING;
    END IF;
END $$;

DO $$
DECLARE
    constraint_name TEXT;
BEGIN
    IF to_regclass('public.moves') IS NOT NULL THEN
        ALTER TABLE moves ADD COLUMN IF NOT EXISTS round_number INTEGER NOT NULL DEFAULT 1;
        ALTER TABLE moves ADD COLUMN IF NOT EXISTS video_offset_ms BIGINT;

        IF to_regclass('public.chat_messages') IS NOT NULL THEN
            ALTER TABLE chat_messages
                ADD COLUMN IF NOT EXISTS game_move_round_number INTEGER;

            UPDATE chat_messages
            SET game_move_round_number = 1
            WHERE game_move_game_id IS NOT NULL
              AND game_move_number IS NOT NULL
              AND game_move_round_number IS NULL;

            FOR constraint_name IN
                SELECT conname FROM pg_constraint
                WHERE conrelid = 'chat_messages'::regclass
                  AND confrelid = 'moves'::regclass
            LOOP
                EXECUTE format('ALTER TABLE chat_messages DROP CONSTRAINT %I', constraint_name);
            END LOOP;
        END IF;

        -- last_move is now derived from the active round's moves.
        IF to_regclass('public.games') IS NOT NULL THEN
            FOR constraint_name IN
                SELECT conname FROM pg_constraint
                WHERE conrelid = 'games'::regclass AND confrelid = 'moves'::regclass
            LOOP
                EXECUTE format('ALTER TABLE games DROP CONSTRAINT %I', constraint_name);
            END LOOP;
            ALTER TABLE games DROP COLUMN IF EXISTS last_move_game_id;
            ALTER TABLE games DROP COLUMN IF EXISTS last_move_number;
        END IF;

        FOR constraint_name IN
            SELECT conname FROM pg_constraint
            WHERE conrelid = 'moves'::regclass AND contype = 'p'
        LOOP
            EXECUTE format('ALTER TABLE moves DROP CONSTRAINT %I', constraint_name);
        END LOOP;
        ALTER TABLE moves ADD CONSTRAINT moves_pkey PRIMARY KEY (game_id, round_number, number);
        ALTER TABLE moves DROP CONSTRAINT IF EXISTS fk_moves_round;
        ALTER TABLE moves ADD CONSTRAINT fk_moves_round
            FOREIGN KEY (game_id, round_number) REFERENCES game_rounds(game_id, number);

        IF to_regclass('public.chat_messages') IS NOT NULL THEN
            ALTER TABLE chat_messages DROP CONSTRAINT IF EXISTS fk_chat_messages_game_move_round;
            ALTER TABLE chat_messages
                ADD CONSTRAINT fk_chat_messages_game_move_round
                FOREIGN KEY (game_move_game_id, game_move_round_number, game_move_number)
                REFERENCES moves(game_id, round_number, number);
        END IF;
    END IF;
END $$;

DO $$
DECLARE
    constraint_name TEXT;
BEGIN
    IF to_regclass('public.game_recording') IS NOT NULL THEN
        ALTER TABLE game_recording ADD COLUMN IF NOT EXISTS id VARCHAR(255);
        ALTER TABLE game_recording ADD COLUMN IF NOT EXISTS round_number INTEGER NOT NULL DEFAULT 1;
        UPDATE game_recording SET id = game_id || ':1' WHERE id IS NULL;
        ALTER TABLE game_recording ALTER COLUMN id SET NOT NULL;
        ALTER TABLE game_recording ALTER COLUMN egress_id DROP NOT NULL;
        FOR constraint_name IN
            SELECT conname FROM pg_constraint
            WHERE conrelid = 'game_recording'::regclass AND contype = 'p'
        LOOP
            EXECUTE format('ALTER TABLE game_recording DROP CONSTRAINT %I', constraint_name);
        END LOOP;
        ALTER TABLE game_recording ADD CONSTRAINT game_recording_pkey PRIMARY KEY (id);
        ALTER TABLE game_recording DROP CONSTRAINT IF EXISTS uq_game_recording_round;
        ALTER TABLE game_recording ADD CONSTRAINT uq_game_recording_round UNIQUE (game_id, round_number);
        ALTER TABLE game_recording DROP CONSTRAINT IF EXISTS fk_game_recording_round;
        ALTER TABLE game_recording ADD CONSTRAINT fk_game_recording_round
            FOREIGN KEY (game_id, round_number) REFERENCES game_rounds(game_id, number);
    END IF;
END $$;
