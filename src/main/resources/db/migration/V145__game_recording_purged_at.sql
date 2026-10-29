-- A recording is stamped when the retention sweep deletes it (EG-639). Thirty
-- days after a round's recording ends its objects are deleted by prefix, unless
-- a case about the game still holds them; the row stays, so the round still
-- reads as recorded, with no video left to hand out.
--
-- game_recording.purged_at: TIMESTAMP(6) WITH TIME ZONE, like
-- recording_started_at and recording_ended_at beside it; the entity maps all
-- three as java.time.Instant. Null for every recording the sweep has not
-- reached, which is all of them when this runs. The entity declares the column
-- too; Flyway runs before ddl-auto, so the migration adds it.
--
-- Nothing is backfilled: no recording has been purged before the sweep exists.
--
-- Guarded and idempotent, like V139 to V142.

DO $$
BEGIN
    IF to_regclass('public.game_recording') IS NULL THEN
        RETURN;
    END IF;

    ALTER TABLE game_recording ADD COLUMN IF NOT EXISTS purged_at TIMESTAMP(6) WITH TIME ZONE NULL;
END $$;
