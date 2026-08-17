-- Widen user_roles.roles for UserRole.MODERATOR.
--
-- The third instance of the same defect as V62 and V65, and the furthest
-- reaching. `user_roles` is created by ddl-auto, Hibernate emits a CHECK for the
-- @Enumerated collection, and `update` never widens it when the enum gains a
-- value. MODERATOR shipped with the Tribunal without a migration.
--
-- The consequence is that on any database created before that value existed
-- **nobody can be granted MODERATOR at all** — the insert violates this
-- constraint. TribunalModeratorService.moderatorNicknames() therefore returns an
-- empty list, every case is opened with zero reviewers assigned, and no case can
-- ever reach a verdict. The whole adjudication pipeline is inert, silently: cases
-- open, sit at OPEN forever, and nothing logs an error because assigning zero
-- reviewers is not itself a failure.
--
-- Guarded and idempotent, like the rest.
DO $$
BEGIN
    IF to_regclass('public.user_roles') IS NOT NULL THEN
        ALTER TABLE user_roles DROP CONSTRAINT IF EXISTS user_roles_roles_check;

        ALTER TABLE user_roles ADD CONSTRAINT user_roles_roles_check
            CHECK (roles IN ('ANONYMOUS', 'USER', 'MODERATOR', 'ADMIN'));
    END IF;
END $$;
