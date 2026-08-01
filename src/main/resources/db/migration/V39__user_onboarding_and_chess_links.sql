-- Post-signup onboarding + verified rating-site handles.
--
-- onboarding_completed_at gates the wizard: null => the router shows the 4-step
-- onboarding once (finishing OR skipping stamps it). lichess/chessdotcom hold the
-- VERIFIED external username shown on the profile "About me" card exactly like the
-- fide/twitch social links (display-only here); the verification workflow and the
-- per-speed rating snapshot live in linked_chess_accounts (V40).
--
-- Columns are also created by Hibernate (ddl-auto=update); guarded + idempotent.
DO $$
BEGIN
    IF to_regclass('public.users') IS NOT NULL THEN
        ALTER TABLE users ADD COLUMN IF NOT EXISTS onboarding_completed_at TIMESTAMP;
        ALTER TABLE users ADD COLUMN IF NOT EXISTS lichess VARCHAR(255);
        ALTER TABLE users ADD COLUMN IF NOT EXISTS chessdotcom VARCHAR(255);
    END IF;
END $$;
