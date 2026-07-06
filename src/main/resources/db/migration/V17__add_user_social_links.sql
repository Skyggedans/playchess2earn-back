-- Social-media handles shown on the profile "About me" card (display-only).
-- Columns are also created by Hibernate (ddl-auto=update); guarded + idempotent.
DO $$
BEGIN
    IF to_regclass('public.users') IS NOT NULL THEN
        ALTER TABLE users ADD COLUMN IF NOT EXISTS twitch VARCHAR(255);
        ALTER TABLE users ADD COLUMN IF NOT EXISTS youtube VARCHAR(255);
        ALTER TABLE users ADD COLUMN IF NOT EXISTS x VARCHAR(255);
        ALTER TABLE users ADD COLUMN IF NOT EXISTS discord VARCHAR(255);
    END IF;
END $$;
