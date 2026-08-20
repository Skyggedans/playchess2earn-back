-- Sign-in by Ethereum signature (EIP-4361).

-- (1) Widen users.provider for AuthProvider.WALLET.
--
-- The fourth instance of the same defect V62, V65 and V66 exist to fix: `users`
-- is created by ddl-auto, Hibernate emits a CHECK for the @Enumerated(STRING)
-- `provider` column, and `update` NEVER widens it when the enum gains a value.
-- Without this, every wallet sign-UP fails at insert on any database created
-- before WALLET existed.
DO $$
BEGIN
    IF to_regclass('public.users') IS NOT NULL THEN
        ALTER TABLE users DROP CONSTRAINT IF EXISTS users_provider_check;

        ALTER TABLE users ADD CONSTRAINT users_provider_check
            CHECK (provider IS NULL OR provider IN ('LOCAL', 'GOOGLE', 'FACEBOOK', 'WALLET'));
    END IF;
END $$;

-- (2) user_wallets: the FK, the unique index and the lowercase CHECK that
--     ddl-auto will not create. Guarded on `users` because on a fresh database
--     Flyway runs before Hibernate has created it.
DO $$
BEGIN
    IF to_regclass('public.users') IS NOT NULL THEN
        CREATE TABLE IF NOT EXISTS user_wallets (
            id           bigint       PRIMARY KEY,
            user_id      bigint       NOT NULL REFERENCES users (id),
            address      varchar(42)  NOT NULL,
            chain_id     bigint       NOT NULL,
            linked_at    timestamp(6) NOT NULL,
            last_used_at timestamp(6),
            created_at   timestamp(6),
            updated_at   timestamp(6)
        );

        -- One address, one account. This is the authentication boundary, not a
        -- hint: two sign-ups racing the same address is exactly what the
        -- service-level findByAddress check cannot see.
        CREATE UNIQUE INDEX IF NOT EXISTS uq_user_wallets_address ON user_wallets (address);
        CREATE INDEX IF NOT EXISTS idx_user_wallets_user ON user_wallets (user_id);

        -- Every read and write lowercases first; a checksummed row would simply
        -- stop matching, silently and forever.
        ALTER TABLE user_wallets DROP CONSTRAINT IF EXISTS user_wallets_address_lower;
        ALTER TABLE user_wallets ADD CONSTRAINT user_wallets_address_lower
            CHECK (address = lower(address) AND address ~ '^0x[0-9a-f]{40}$');
    END IF;
END $$;
