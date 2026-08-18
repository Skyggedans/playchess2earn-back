-- A user's standing instruction to file a withdrawal once their balance rises
-- above a threshold.
--
-- One row per user: the UNIQUE on user_id is what makes the scheduler's "this
-- user's instruction" have exactly one answer. Without it two rows would file
-- two withdrawals on the same tick, against the same balance.
--
-- No "last run at" column by design: create() reserves the funds, so the next
-- tick reads an available balance already under the threshold.
--
-- Also created by Hibernate (ddl-auto=update). Guarded and idempotent.

CREATE TABLE IF NOT EXISTS crypto_auto_withdrawals (
    id            BIGSERIAL      PRIMARY KEY,
    user_id       BIGINT         NOT NULL REFERENCES users(id),
    enabled       BOOLEAN        NOT NULL DEFAULT false,
    threshold_usd NUMERIC(18, 4) NOT NULL CHECK (threshold_usd > 0),
    network       VARCHAR(255)   NOT NULL CHECK (network IN ('ETH', 'TRX')),
    token         VARCHAR(255)   NOT NULL CHECK (token IN ('USDT', 'USDC')),
    to_address    VARCHAR(255)   NOT NULL,
    created_at    TIMESTAMP,
    updated_at    TIMESTAMP,

    CONSTRAINT uk_crypto_auto_withdrawals_user UNIQUE (user_id)
);
