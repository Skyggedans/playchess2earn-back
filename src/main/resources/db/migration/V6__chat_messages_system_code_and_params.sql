-- SYSTEM chat messages carry a stable code (the client's i18n key) plus
-- parameters, so clients render the localized string themselves; content keeps
-- the server-rendered fallback.
DO $$
BEGIN
    IF to_regclass('public.chat_messages') IS NOT NULL THEN
        ALTER TABLE chat_messages ADD COLUMN IF NOT EXISTS system_code VARCHAR(255);
        ALTER TABLE chat_messages ADD COLUMN IF NOT EXISTS params JSONB NOT NULL DEFAULT '{}'::jsonb;
    END IF;
END $$;
