-- Total engaged play time per game (ms), summed from capped per-move deltas and
-- set when a game reaches a terminal status. Backs the profile "spent playing"
-- stat and works for unlimited games (no clock budget needed). Existing rows are
-- filled by GameDurationBackfillRunner on startup.
-- Column is also created by Hibernate (ddl-auto=update); guarded + idempotent.
DO $$
BEGIN
    IF to_regclass('public.games') IS NOT NULL THEN
        ALTER TABLE games ADD COLUMN IF NOT EXISTS duration_ms BIGINT;
    END IF;
END $$;
