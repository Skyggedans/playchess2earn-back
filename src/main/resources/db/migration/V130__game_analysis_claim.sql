-- EG-529: a round's engine pass is claimed before it runs.
--
-- The claim is `status = 'RUNNING'` plus who took it and when, written by one
-- conditional UPDATE (`... where status = 'PENDING'`), so two replicas reaching
-- the same row cannot both run it, and a claim older than the engine call's own
-- timeout can be handed back. The columns are added here, not left to
-- Hibernate: Flyway runs first.
--
-- RUNNING is a new value of a STRING enum. V7 created the table, so production
-- has no CHECK on `status`; a database where Hibernate created it carries one
-- that lists PENDING, READY and FAILED only, and would refuse every claim. Both
-- end with the same constraint.
DO $$
BEGIN
    IF to_regclass('public.game_analyses') IS NULL THEN
        RETURN;
    END IF;

    ALTER TABLE game_analyses ADD COLUMN IF NOT EXISTS claimed_at timestamp(6) with time zone;
    ALTER TABLE game_analyses ADD COLUMN IF NOT EXISTS claimed_by varchar(64);

    ALTER TABLE game_analyses DROP CONSTRAINT IF EXISTS game_analyses_status_check;
    ALTER TABLE game_analyses ADD CONSTRAINT game_analyses_status_check
        CHECK (status IN ('PENDING', 'RUNNING', 'READY', 'FAILED'));
END $$;
