-- An account lock now has a kind (EG-782). FREEZE -- an investigation or a
-- fair-play review -- keeps the player's wallet history and their withdrawal
-- of what is left; BAN -- fraud -- closes both. Play, deposits, stakes and
-- tournament entry stay refused under either.
--
-- Every lock written before the kind existed is a FREEZE: until now a locked
-- player kept their wallet history and their withdrawal, and this keeps that.
-- The column's default fills them, and stays as the default for any insert
-- that does not name one. A BAN is only ever an admin's explicit decision.
-- NOT NULL, because an unknown kind would leave the wallet endpoints guessing.
--
-- An @Enumerated(STRING) column, so its CHECK is spelled out here: ddl-auto
-- adds no constraint to a column that already exists, and would never widen
-- one. Named as Hibernate names its own, so a later widening finds it.
--
-- Guarded: a fresh database has no account_locks until V32 or Hibernate
-- creates it, and then there is nothing to migrate.
DO $$
BEGIN
    IF to_regclass('public.account_locks') IS NULL THEN
        RETURN;
    END IF;

    ALTER TABLE account_locks ADD COLUMN IF NOT EXISTS kind VARCHAR(16) NOT NULL DEFAULT 'FREEZE';

    ALTER TABLE account_locks DROP CONSTRAINT IF EXISTS account_locks_kind_check;
    ALTER TABLE account_locks
        ADD CONSTRAINT account_locks_kind_check CHECK (kind IN ('FREEZE', 'BAN'));
END
$$;
