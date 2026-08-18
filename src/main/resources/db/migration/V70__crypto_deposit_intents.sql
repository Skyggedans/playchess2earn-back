-- The deposit wizard's "send exactly $X" contract: a statement of what a user is
-- about to send, so the screen can show it landing and name an under- or
-- overpayment instead of leaving them to compare numbers themselves.
--
-- It is reporting only. Nothing here gates money. An inbound transfer is
-- credited in full, at face value, whether or not it matches an intent, whether
-- or not the intent has lapsed, whether or not one was ever created, and whether
-- or not it is even the token the user said. The crediting path does not read
-- intent_id at all. The address is permanent and is NOT rotated when an intent
-- expires -- what expires is the request, never the address.
--
-- The reported state -- awaiting / partial / matched / overpaid / expired -- is
-- deliberately NOT a column. Its inputs move on their own: confirmations tick
-- with the chain and the window lapses with the clock, with no event at all. A
-- stored copy would have to be rewritten from three places across two monitors
-- plus a scheduler purely to age rows out, and a missed write leaves a stale
-- number on a money screen. Only `status` -- may a new transfer attach to this --
-- is written down.
--
-- Also created by Hibernate (ddl-auto=update), except the partial unique index,
-- which it cannot express. Guarded and idempotent. Enum CHECKs match the Kotlin
-- enums; adding a value needs a follow-up widening migration (V21/V29 pattern).

CREATE TABLE IF NOT EXISTS crypto_deposit_intents (
    id                  BIGSERIAL      PRIMARY KEY,
    user_id             BIGINT         NOT NULL REFERENCES users(id),
    address_id          BIGINT         NOT NULL REFERENCES crypto_addresses(id),
    network             VARCHAR(255)   NOT NULL CHECK (network IN ('ETH', 'TRX')),
    token               VARCHAR(255)   NOT NULL CHECK (token IN ('USDT', 'USDC')),
    expected_amount_usd NUMERIC(18, 4) NOT NULL CHECK (expected_amount_usd > 0),
    status              VARCHAR(255)   NOT NULL
        CHECK (status IN ('OPEN', 'CANCELLED', 'SUPERSEDED')),
    expires_at          TIMESTAMP      NOT NULL,
    closed_at           TIMESTAMP,
    created_at          TIMESTAMP,
    updated_at          TIMESTAMP
);

CREATE INDEX IF NOT EXISTS idx_crypto_deposit_intents_user
    ON crypto_deposit_intents (user_id, created_at);

-- At most one open request per user, network and token. This is what makes
-- "attach the transfer to the open request" have exactly one answer instead of
-- an ordering question, and it is what a racing second POST collides with.
--
-- Partial, because cancelled and superseded rows accumulate forever and must not
-- collide with each other. expires_at deliberately does not appear: now() is not
-- immutable and cannot sit in an index predicate, so a lapsed request keeps
-- holding the slot until the next create supersedes it -- which is exactly what
-- create does.
CREATE UNIQUE INDEX IF NOT EXISTS uq_crypto_deposit_intents_open
    ON crypto_deposit_intents (user_id, network, token)
    WHERE status = 'OPEN';

DO $$
BEGIN
    IF to_regclass('public.crypto_deposits') IS NOT NULL THEN
        -- Nullable, and staying nullable: a transfer matching no request is the
        -- ordinary case, not an error.
        ALTER TABLE crypto_deposits ADD COLUMN IF NOT EXISTS intent_id BIGINT;

        ALTER TABLE crypto_deposits DROP CONSTRAINT IF EXISTS fk_crypto_deposits_intent;
        ALTER TABLE crypto_deposits ADD CONSTRAINT fk_crypto_deposits_intent
            FOREIGN KEY (intent_id) REFERENCES crypto_deposit_intents(id);

        CREATE INDEX IF NOT EXISTS idx_crypto_deposits_intent
            ON crypto_deposits (intent_id)
            WHERE intent_id IS NOT NULL;
    END IF;
END $$;
