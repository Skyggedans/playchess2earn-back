-- Opens the Google accounts the old sign-in code never opened.
--
-- Until aa4df31 `createOauth2User` never set `enabled`, the entity defaulted
-- it to false, and nothing on the Google path ever read it -- so every Google
-- account opened before that commit sits at `enabled = false` and has signed
-- in regardless. V76 could not tell such a row from a closed account and left
-- its `email_confirmed_at` null too, on purpose.
--
-- `CustomOAuth2UserService` now refuses a disabled account (a closed one must
-- not come back to life through Google), which without this backfill locks
-- every one of those players out for good: no password to fall back on, no
-- link to resend. This is the data fix the owner named for prod (six rows,
-- user 1 among them), narrowed by the one thing that DOES tell the two kinds
-- apart today: since the split a Google account is confirmed on arrival, so a
-- disabled row WITH a timestamp was closed on purpose and stays closed. A
-- disabled row without one predates the split and was never flagged.
--
-- The residual ambiguity V76 named is still there -- a Google account closed
-- before the split looks exactly like one that was never opened -- and is
-- resolved the way the owner already chose for the rows on prod.
--
-- Guarded like V76: `users` is Hibernate-owned, and a test slice can have the
-- migration history without the table.
DO $$
BEGIN
    IF to_regclass('public.users') IS NULL THEN
        RETURN;
    END IF;

    -- The proof is the same one V76 granted: the account was in use. now()
    -- only for a row that somehow has no creation time, so the flag and the
    -- timestamp cannot come apart again.
    UPDATE users
    SET enabled            = true,
        email_confirmed_at = COALESCE(created_at, now())
    WHERE provider = 'GOOGLE'
      AND enabled = false
      AND email_confirmed_at IS NULL;
END $$;
