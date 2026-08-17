-- Two defects in chat_messages, both invisible on a freshly created database
-- and both fatal on an existing one.
--
-- 1. The type CHECK was never widened. chat_messages is created by ddl-auto,
--    and Hibernate emits a CHECK for @Enumerated(STRING) but never widens it
--    when the enum gains a value. SPECTATOR and TOURNAMENT were both added
--    without a migration, so on any database created before them every
--    spectator and every arena message fails with a check-constraint
--    violation. Recreated here with the full current value set.
--
-- 2. content had no explicit length, so ddl-auto created varchar(255). A longer
--    message fails at saveAndFlush with a DataIntegrityViolationException,
--    which is not a StompException — ControllerAdvice never sees it, so the
--    message is dropped with no feedback to the sender at all. varchar -> text
--    is a metadata-only change in Postgres; no table rewrite.
--
-- Guarded and idempotent, like every other chat_messages migration: the table
-- is owned by ddl-auto, so it may legitimately not exist yet.
DO $$
BEGIN
    IF to_regclass('public.chat_messages') IS NOT NULL THEN
        ALTER TABLE chat_messages DROP CONSTRAINT IF EXISTS chat_messages_type_check;

        ALTER TABLE chat_messages ADD CONSTRAINT chat_messages_type_check
            CHECK (type IN (
                'PRIVATE',
                'IN_GAME',
                'SPECTATOR',
                'SYSTEM',
                'TOURNAMENT'
            ));

        ALTER TABLE chat_messages ALTER COLUMN content TYPE TEXT;
    END IF;
END $$;
