-- Splits `users.enabled` into "account is open" + "e-mail is proven", and gives
-- `tokens` the kind and expiry it never had.
--
-- Both tables are created by Hibernate (ddl-auto=update), not by this migration
-- set, so the columns themselves arrive with the entity change. What ddl-auto
-- CANNOT do is backfill, retire unusable rows, or index -- which is all this file
-- does. Guarded on the table existing because on a fresh database Flyway runs
-- before Hibernate has created it.

DO $$
BEGIN
    IF to_regclass('public.users') IS NOT NULL
        AND EXISTS (SELECT 1 FROM information_schema.columns
                    WHERE table_name = 'users' AND column_name = 'email_confirmed_at')
    THEN
        -- Every account that was usable before this deploy stays usable. `enabled`
        -- meant "confirmed" up to now, so a true here IS the historical proof.
        --
        -- Rows with enabled = false are left alone deliberately. That flag was
        -- overloaded, so such a row is either an unconfirmed sign-up or a closed
        -- account, and nothing in the data tells them apart. Granting confirmation
        -- to the set would re-open every deleted account; the safe reading is to
        -- grant it to neither and let a real sign-up flow re-prove the address.
        UPDATE users
        SET email_confirmed_at = created_at
        WHERE enabled = true
          AND email_confirmed_at IS NULL;
    END IF;
END $$;

DO $$
BEGIN
    IF to_regclass('public.tokens') IS NOT NULL THEN
        -- Existing rows cannot be salvaged: until now confirm tokens and
        -- password-reset tokens shared this table with nothing to tell them
        -- apart, so any `type` we invented would be a coin flip -- and guessing
        -- "confirm" for a live reset link would let it verify an address instead.
        -- These tokens live 1-24h, so the blast radius is the handful of links
        -- sent in the hour before deploy; their owners re-request and move on.
        DELETE FROM tokens;

        -- Redemption looks a token up by its value on every click, and expiry
        -- sweeps read (user_id, type). Neither had an index.
        CREATE UNIQUE INDEX IF NOT EXISTS uq_tokens_token ON tokens (token);
        CREATE INDEX IF NOT EXISTS idx_tokens_user_type ON tokens (user_id, type);
    END IF;
END $$;
