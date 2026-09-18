-- Widen user_roles.roles for UserRole.SERVICE.
--
-- Same defect class as V62, V65 and V66: `user_roles` is created by ddl-auto,
-- Hibernate emits a CHECK for the @Enumerated collection, and `update` never
-- widens it when the enum gains a value. Without this the provisioner that
-- creates the deploy canary's accounts from SERVICE_ACCOUNTS would fail on the
-- insert of the SERVICE role on every database that predates it.
--
-- Guarded and idempotent, like the rest.
DO $$
BEGIN
    IF to_regclass('public.user_roles') IS NOT NULL THEN
        ALTER TABLE user_roles DROP CONSTRAINT IF EXISTS user_roles_roles_check;

        ALTER TABLE user_roles ADD CONSTRAINT user_roles_roles_check
            CHECK (roles IN ('ANONYMOUS', 'USER', 'MODERATOR', 'ADMIN', 'SERVICE'));
    END IF;
END $$;
