-- The live pulse counts today's scored games on every publish interval.
--
-- The two existing indexes on this table both lead with `nickname`, which is
-- right for the detector's per-player windows and useless for a count across
-- every player in a day: without this one, a platform-wide "games verified
-- today" is a sequential scan of the whole report table, five seconds apart,
-- forever.
--
-- Index is also created by Hibernate (ddl-auto=update); guarded + idempotent.
DO $$
BEGIN
    IF to_regclass('public.fairplay_reports') IS NOT NULL THEN
        CREATE INDEX IF NOT EXISTS idx_fairplay_reports_created_at
            ON fairplay_reports (created_at);
    END IF;
END $$;
