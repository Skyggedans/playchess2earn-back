-- Bind a sponsored tournament to the brand that paid for it, and to the person
-- whose balance is actually carrying the contribution.
--
-- Until now "sponsored" meant a free-text name in a column, which any
-- authenticated caller could set to anything alongside any sum — and the money
-- came off the *organizer's* balance regardless. Three columns fix that:
--
--   sponsor_id              the registered brand, or NULL for the credit-only
--                           case (an organizer thanking a brand with no account
--                           here, which can never carry money)
--   sponsor_slug            snapshotted so the header links to /sponsor/{slug}
--                           without a join
--   sponsor_funder_user_id  whose balance the contribution was escrowed against,
--                           captured at create time
--
-- WHY THE FUNDER IS CAPTURED RATHER THAN LOOKED UP
--
-- Billing changes hands. Settlement runs weeks after creation and must charge
-- the person who was actually held, not whoever holds billing by then. This is
-- the same doctrine V47 states for every other money-deciding term: it lives on
-- the row, and is never re-read from configuration at settlement time.
--
-- WHY THE BACKFILL COMES BEFORE THE CHECK
--
-- Sponsored tournaments already exist, and their contribution came off the
-- organizer. The CHECK says no sponsor money may exist without somebody to
-- charge; applied first it would abort on every one of those rows, and every
-- migration after this one would become unrunnable in isolation. So the
-- backfill names the organizer as the historical funder — which is the truth
-- for those events — and only then is the invariant enforced.
--
-- No foreign key from sponsor_id to sponsors(id): a brand may be closed, and a
-- finished event keeps naming the brand that funded it. Same reasoning
-- account_locks.case_id gives.

DO $$
BEGIN
    IF to_regclass('public.tournaments') IS NULL THEN
        RETURN;
    END IF;

    ALTER TABLE tournaments ADD COLUMN IF NOT EXISTS sponsor_id BIGINT;
    ALTER TABLE tournaments ADD COLUMN IF NOT EXISTS sponsor_slug VARCHAR(64);
    ALTER TABLE tournaments ADD COLUMN IF NOT EXISTS sponsor_funder_user_id BIGINT;

    -- Before the CHECK, never after.
    UPDATE tournaments
       SET sponsor_funder_user_id = organizer_id
     WHERE sponsor_amount > 0
       AND sponsor_funder_user_id IS NULL;

    ALTER TABLE tournaments DROP CONSTRAINT IF EXISTS ck_tournaments_sponsor_funder;
    ALTER TABLE tournaments ADD CONSTRAINT ck_tournaments_sponsor_funder
        CHECK (sponsor_amount = 0 OR sponsor_funder_user_id IS NOT NULL);

    -- Backs the brand page's event list. Partial for the same reason
    -- idx_tournaments_sponsored is: sponsored events are a small minority.
    --
    -- Inside the guard, not after it: left outside, this one statement made the
    -- whole migration fail on a schema with no `tournaments` — which is exactly
    -- what the guard above was added to prevent, and exactly the mistake V87
    -- makes.
    CREATE INDEX IF NOT EXISTS idx_tournaments_sponsor
        ON tournaments (sponsor_id, starts_at) WHERE sponsor_id IS NOT NULL;
END $$;
