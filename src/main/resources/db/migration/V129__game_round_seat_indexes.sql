-- A player's rounds, found by the seats they had in them (EG-490).
--
-- Every read model that counts games played, results or money now counts
-- rounds — a rematch is a new round under the same game id — and finds a
-- player's rounds by the round's own seats (V128), since every rematch swaps
-- the colours. These are the two indexes that lookup needs, declared on the
-- GameRound entity as well.
--
-- Guarded like V128. On a fresh database the bootstrap callback creates the
-- table before Flyway runs, so the indexes exist from the first boot and
-- Hibernate has nothing to add (FreshDatabaseMigrationTest).
DO $$
BEGIN
    IF to_regclass('public.game_rounds') IS NOT NULL THEN
        CREATE INDEX IF NOT EXISTS idx_game_rounds_white_player ON game_rounds (white_player_id);
        CREATE INDEX IF NOT EXISTS idx_game_rounds_black_player ON game_rounds (black_player_id);
    END IF;
END $$;
