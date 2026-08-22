-- Appeals: a second, linked Tribunal case rather than a table of its own.
--
-- An appeal is the same object as the thing it appeals -- an accusation put to a
-- panel of five who vote blind and need 4 to carry it. Giving it its own entity
-- would have duplicated panel assignment, the unsealed-row-per-reviewer model,
-- castVote, the sealing rules, the blind read layer and the public archive, and
-- would have needed a second voting UI on the client. So an appeal is a
-- tribunal_cases row that points at the case it appeals.
--
-- Two columns live on the APPEAL row (appeal_of_case_id, statement) and two on
-- the ORIGINAL (overturned_at, overturned_by_case_id). The pair on the original
-- is denormalisation with a purpose: the public archive renders every resolved
-- case in one loop, and deriving "was this overturned" from the appeal row would
-- put a per-row query inside it.
--
-- NO CHECK widening. An appeal reuses the existing CaseStatus (OPEN ->
-- RESOLVED), the existing Verdict (NOT_GUILTY = overturned, GUILTY = the verdict
-- stands) and the original's TribunalCaseType. Nothing gains an enum value, so
-- unlike V29/V81 there is no constraint to rewrite here.
--
-- Evidence is TEXT ONLY, deliberately. The mockup offers a dropzone for PGN,
-- images, video and PDF; none of that has a store, a size limit, a scanner or a
-- retention rule behind it, and shipping an upload affordance with none of those
-- is worse than a text box that works.
--
-- Also created by Hibernate (ddl-auto=update); guarded + idempotent, as V61.
DO $$
BEGIN
    IF to_regclass('public.tribunal_cases') IS NOT NULL THEN
        -- On the appeal row: the case being appealed, and the appellant's words.
        ALTER TABLE tribunal_cases ADD COLUMN IF NOT EXISTS appeal_of_case_id BIGINT;
        ALTER TABLE tribunal_cases ADD COLUMN IF NOT EXISTS statement TEXT;

        -- On the original row: stamped when an appeal carries.
        ALTER TABLE tribunal_cases ADD COLUMN IF NOT EXISTS overturned_at TIMESTAMP;
        ALTER TABLE tribunal_cases ADD COLUMN IF NOT EXISTS overturned_by_case_id BIGINT;

        -- "One appeal per case" is a promise the appeal screen makes in writing
        -- ("this is the one appeal this case gets"), so it is guaranteed HERE and
        -- not by the service's existsBy check, which two concurrent submissions
        -- would both pass. Same shape and same reasoning as uq_account_locks_case
        -- (V32).
        CREATE UNIQUE INDEX IF NOT EXISTS uq_tribunal_cases_appeal_of
            ON tribunal_cases (appeal_of_case_id) WHERE appeal_of_case_id IS NOT NULL;

        -- Reading an overturned case out of the archive. Partial: essentially
        -- every row is NULL here.
        CREATE INDEX IF NOT EXISTS idx_tribunal_cases_overturned_by
            ON tribunal_cases (overturned_by_case_id) WHERE overturned_by_case_id IS NOT NULL;
    END IF;
END $$;
