-- Widen the role CHECKs for UserRole.BOT (EG-882).
--
-- Same defect class as V66 and V121: `user_roles` is created by ddl-auto,
-- Hibernate emits a CHECK for the @Enumerated collection, and `update` never
-- widens it when the enum gains a value. Without this the first bot account
-- the server opens fails on the insert of its BOT role, and no bot ever plays.
--
-- `user_role_changes` (V169) carries every UserRole in its CHECK by design,
-- so it is widened in the same step; nobody grants BOT by hand, but the CHECK
-- stays the enum's.
--
-- Guarded and idempotent, like the rest.
DO $$
BEGIN
    IF to_regclass('public.user_roles') IS NOT NULL THEN
        ALTER TABLE user_roles DROP CONSTRAINT IF EXISTS user_roles_roles_check;

        ALTER TABLE user_roles ADD CONSTRAINT user_roles_roles_check
            CHECK (roles IN ('ANONYMOUS', 'USER', 'MODERATOR', 'ADMIN', 'SERVICE', 'BOT'));
    END IF;

    IF to_regclass('public.user_role_changes') IS NOT NULL THEN
        ALTER TABLE user_role_changes DROP CONSTRAINT IF EXISTS user_role_changes_role_check;

        ALTER TABLE user_role_changes ADD CONSTRAINT user_role_changes_role_check
            CHECK (role IN ('ANONYMOUS', 'USER', 'MODERATOR', 'ADMIN', 'SERVICE', 'BOT'));
    END IF;
END $$;
