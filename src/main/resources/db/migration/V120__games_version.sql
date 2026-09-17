-- Games gain an optimistic lock: `version`, bumped by Hibernate on every UPDATE
-- of the row and checked on the way back in (@Version on Game).
--
-- The write path copies the loaded entity and merges the copy back whole
-- (GameService.saveGame); a copy taken from a snapshot the database had moved
-- past overwrote the newer columns without a word -- an evaluation write-back
-- merged over a board that had moved (44b8ce3), and a stale second-level-cache
-- hit on the other replica did the same to the clocks and status. With this
-- column that write fails (OptimisticLockException) and the player is told the
-- board changed, instead of the row quietly losing what the other side wrote.
--
-- BIGINT NOT NULL DEFAULT 0: bigint is Hibernate's type for a non-null Long,
-- and the constant default keeps the ALTER metadata-only on Postgres (no
-- rewrite of a hot table) and an INSERT from a replica still on the previous
-- build valid during the rolling deploy. Zero is also what Hibernate seeds a
-- new row with, so old and new rows are indistinguishable.
--
-- Guarded like every games change since V95: on a fresh database the bootstrap
-- callback (frozen at V116) has already created `games` without this column,
-- so the ALTER runs there too and Hibernate's validate finds it in place.
DO $$
BEGIN
    IF to_regclass('public.games') IS NOT NULL THEN
        ALTER TABLE games ADD COLUMN IF NOT EXISTS version BIGINT NOT NULL DEFAULT 0;
    END IF;
END $$;
