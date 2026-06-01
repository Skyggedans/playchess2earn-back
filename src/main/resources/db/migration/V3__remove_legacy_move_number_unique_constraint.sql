-- A move number is scoped to a round after rematch support was added.
-- Hibernate-created schemas from before that change can still retain a chat
-- FK and UNIQUE (game_id, number), which reject the first move of round 2.
DO $$
DECLARE
    constraint_name TEXT;
BEGIN
    IF to_regclass('public.moves') IS NOT NULL THEN
        IF to_regclass('public.chat_messages') IS NOT NULL THEN
            ALTER TABLE chat_messages
                ADD COLUMN IF NOT EXISTS game_move_round_number INTEGER;

            UPDATE chat_messages
            SET game_move_round_number = 1
            WHERE game_move_game_id IS NOT NULL
              AND game_move_number IS NOT NULL
              AND game_move_round_number IS NULL;

            FOR constraint_name IN
                SELECT c.conname
                FROM pg_constraint c
                WHERE c.conrelid = 'chat_messages'::regclass
                  AND c.confrelid = 'moves'::regclass
            LOOP
                EXECUTE format('ALTER TABLE chat_messages DROP CONSTRAINT %I', constraint_name);
            END LOOP;
        END IF;

        FOR constraint_name IN
            SELECT c.conname
            FROM pg_constraint c
            WHERE c.conrelid = 'moves'::regclass
              AND c.contype = 'u'
              AND (
                  SELECT array_agg(a.attname ORDER BY a.attname)
                  FROM unnest(c.conkey) AS key_column(attnum)
                  JOIN pg_attribute a
                    ON a.attrelid = c.conrelid
                   AND a.attnum = key_column.attnum
              ) = ARRAY['game_id', 'number']::name[]
        LOOP
            EXECUTE format('ALTER TABLE moves DROP CONSTRAINT %I', constraint_name);
        END LOOP;

        IF to_regclass('public.chat_messages') IS NOT NULL THEN
            ALTER TABLE chat_messages
                ADD CONSTRAINT fk_chat_messages_game_move_round
                FOREIGN KEY (game_move_game_id, game_move_round_number, game_move_number)
                REFERENCES moves(game_id, round_number, number);
        END IF;
    END IF;
END $$;
