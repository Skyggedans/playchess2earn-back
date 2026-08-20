-- Splits `users.enabled` into "account is open" + "e-mail is proven", and gives
-- `tokens` the kind and expiry it never had.
--
-- Flyway runs BEFORE Hibernate's ddl-auto, so this cannot lean on the entity
-- change to have added the columns: it adds them itself, then migrates the data.
-- Hibernate's later `update` sees them already present and leaves them alone.
-- The indexes are declared on the entity instead, because on a genuinely fresh
-- database the tables do not exist at this point at all and these blocks skip.

DO $$
BEGIN
    IF to_regclass('public.users') IS NULL THEN
        RETURN;
    END IF;

    ALTER TABLE users ADD COLUMN IF NOT EXISTS email_confirmed_at timestamp(6);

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
END $$;

DO $$
BEGIN
    IF to_regclass('public.tokens') IS NULL THEN
        RETURN;
    END IF;

    ALTER TABLE tokens ADD COLUMN IF NOT EXISTS type varchar(255);
    ALTER TABLE tokens ADD COLUMN IF NOT EXISTS expires_at timestamp(6);

    -- Existing rows cannot be salvaged: until now confirm tokens and
    -- password-reset tokens shared this table with nothing to tell them apart,
    -- so any `type` we invented would be a coin flip -- and guessing "confirm"
    -- for a live reset link would let it verify an address instead. These tokens
    -- live 1-24h, so the blast radius is the handful of links sent in the hour
    -- before deploy; their owners request another and move on.
    DELETE FROM tokens;
END $$;
