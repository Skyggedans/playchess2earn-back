-- When a game's money was settled, as opposed to when its row was last touched.
--
-- The Watch hub's rail asks two questions with two different windows -- biggest
-- pools in the last 24h, biggest winnings since 00:00 UTC -- and `updated_at`
-- can answer neither: it moves whenever anything writes the row again, so a
-- terminal game re-saved by a later sweep drifts into today's numbers.
--
-- Backfilled from `updated_at` because for a settled game that is the closest
-- thing to a settlement time we have; it is only ever wrong for rows that were
-- touched after settling, which is the very drift the column exists to stop
-- from spreading further.
--
-- Column is also created by Hibernate (ddl-auto=update); guarded + idempotent.
DO $$
BEGIN
    IF to_regclass('public.games') IS NOT NULL THEN
        ALTER TABLE games ADD COLUMN IF NOT EXISTS settled_at TIMESTAMP;

        UPDATE games
        SET settled_at = updated_at
        WHERE settled_at IS NULL
          AND settled IS TRUE;

        CREATE INDEX IF NOT EXISTS idx_games_settled_at
            ON games (settled_at DESC)
            WHERE settled IS TRUE;
    END IF;
END $$;
