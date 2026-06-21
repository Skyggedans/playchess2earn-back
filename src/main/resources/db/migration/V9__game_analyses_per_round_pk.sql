-- Analyses are now stored per (game, round) so each round of a rematch series
-- can be analysed and reviewed independently. Widen the primary key from
-- (game_id) to (game_id, round_number).
DO $$
BEGIN
    IF to_regclass('public.game_analyses') IS NOT NULL THEN
        ALTER TABLE game_analyses DROP CONSTRAINT IF EXISTS game_analyses_pkey;
        ALTER TABLE game_analyses ALTER COLUMN round_number SET NOT NULL;
        ALTER TABLE game_analyses ADD PRIMARY KEY (game_id, round_number);
    END IF;
END $$;
