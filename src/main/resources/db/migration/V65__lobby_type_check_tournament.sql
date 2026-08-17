-- Widen lobby.type for GameType.TOURNAMENT.
--
-- Same defect as V62, one table over: `lobby` is created by ddl-auto, Hibernate
-- emits a CHECK for the @Enumerated column, and `update` never widens it when
-- the enum gains a value. GameType.TOURNAMENT shipped with the tournament
-- module without one.
--
-- The consequence is not cosmetic. TournamentArenaService opens every pairing by
-- inserting a lobby row of type TOURNAMENT, so on any database created before
-- that value existed the insert violates this constraint and the whole tick
-- rolls back — once a second, forever:
--
--   Failed to open a tournament pairing in <id>: new row for relation "lobby"
--   violates check constraint "lobby_type_check"
--
-- An arena therefore starts, shows "Arena in progress", and never pairs anybody.
-- Only a database built fresh from the current entities behaves, which is why
-- every test is green.
--
-- Guarded and idempotent, like the rest.
DO $$
BEGIN
    IF to_regclass('public.lobby') IS NOT NULL THEN
        ALTER TABLE lobby DROP CONSTRAINT IF EXISTS lobby_type_check;

        ALTER TABLE lobby ADD CONSTRAINT lobby_type_check
            CHECK (type IN ('PUBLIC', 'CHALLENGE', 'TOURNAMENT'));
    END IF;
END $$;
