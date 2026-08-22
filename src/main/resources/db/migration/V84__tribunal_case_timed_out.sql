-- Marks a case that was decided because its clock ran out rather than because
-- the panel finished.
--
-- Until now nothing read `closes_at` as a predicate: a case missing one of five
-- votes stayed OPEN forever, and PayoutHoldAdapter.hasOpenEngineCase held the
-- accused player's withdrawals for exactly as long -- which is to say, for good.
-- The sweeper that fixes that has to record WHY a verdict was reached, because
-- three things downstream give the wrong answer otherwise:
--
--   * The public archive would show a verdict from a two-person panel with no
--     hint that the other three never voted.
--   * The auto-detector's reopen cooldown treats an acquittal as 30 days of
--     immunity. A cheat must not earn that by the panel simply not showing up.
--   * Reviewer accuracy is scored against the verdict. Everybody who voted
--     GUILTY on a case nobody else finished would take a hit for a verdict no
--     panel ever reached.
--
-- Boolean rather than another CaseStatus value on purpose: a timed-out case IS
-- resolved, and adding a status would mean widening V28's CHECK and revisiting
-- every `status = 'RESOLVED'` query in the archive and the counts.
--
-- No new index: idx_tribunal_cases_status is already (status, closes_at), which
-- is exactly the sweeper's predicate.
--
-- Also created by Hibernate (ddl-auto=update); guarded + idempotent, as V61.
DO $$
BEGIN
    IF to_regclass('public.tribunal_cases') IS NOT NULL THEN
        ALTER TABLE tribunal_cases ADD COLUMN IF NOT EXISTS timed_out BOOLEAN NOT NULL DEFAULT false;
    END IF;
END $$;
