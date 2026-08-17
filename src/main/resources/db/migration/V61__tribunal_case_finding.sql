-- Ties the cases that came from one collusion finding back together.
--
-- `tribunal_cases` holds exactly one accused, and win-trading involves two, so a
-- pair becomes two cases. Making the entity multi-accused would touch `resolve`,
-- the account lock, the reputation event, the DTOs and the public archive — all
-- of which correctly assume one person. One nullable column does the job.
--
-- What it does NOT do is make the two decide together: `assignReviewers` draws a
-- fresh panel per case and they vote blind, so the two halves of a pair can come
-- back with different verdicts on identical evidence. This column makes that
-- visible to a reviewer rather than pretending it cannot happen.
--
-- No CHECK widening needed — V28 already permits every TribunalCaseType value,
-- including WIN_TRADING and MULTI_ACCOUNTING, which nothing has ever written.
DO $$
BEGIN
    IF to_regclass('public.tribunal_cases') IS NOT NULL THEN
        ALTER TABLE tribunal_cases ADD COLUMN IF NOT EXISTS finding_id BIGINT;

        CREATE INDEX IF NOT EXISTS idx_tribunal_cases_finding
            ON tribunal_cases (finding_id) WHERE finding_id IS NOT NULL;
    END IF;
END $$;
