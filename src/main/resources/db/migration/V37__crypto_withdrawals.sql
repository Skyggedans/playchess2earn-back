-- Crypto Stage 4: outbound withdrawals. Funds are held in user_balances.pending
-- from REQUESTED and leave the ledger only on COMPLETED (a CRYPTO_WITHDRAWAL row);
-- REJECTED/FAILED return the hold. amount is the on-chain token amount
-- NUMERIC(36,18); the *_usd columns are NUMERIC(18,4). approved_by is the admin
-- id as a scalar (no FK, matching the repo's cross-module id style).
--
-- Also created by Hibernate (ddl-auto=update); guarded + idempotent. Enum CHECKs
-- match the Kotlin enums; widening needs a follow-up migration (V21/V29 pattern).

CREATE TABLE IF NOT EXISTS crypto_withdrawals (
    id                  BIGSERIAL      PRIMARY KEY,
    user_id             BIGINT         NOT NULL REFERENCES users(id),
    network             VARCHAR(255)   NOT NULL CHECK (network IN ('ETH', 'TRX')),
    token               VARCHAR(255)   NOT NULL CHECK (token IN ('USDT', 'USDC')),
    to_address          VARCHAR(64)    NOT NULL,
    amount              NUMERIC(36, 18) NOT NULL,
    amount_usd          NUMERIC(18, 4)  NOT NULL,
    fee_usd             NUMERIC(18, 4)  NOT NULL,
    total_charge_usd    NUMERIC(18, 4)  NOT NULL,
    status              VARCHAR(255)   NOT NULL
        CHECK (status IN ('REQUESTED', 'APPROVED', 'PROCESSING', 'COMPLETED', 'REJECTED', 'FAILED')),
    approved_by         BIGINT,
    rejection_reason    VARCHAR(255),
    failure_reason      VARCHAR(255),
    tx_hash             VARCHAR(255),
    replacement_tx_hash VARCHAR(255),
    nonce               BIGINT,
    network_fee         NUMERIC(36, 18),
    submitted_at        TIMESTAMP,
    created_at          TIMESTAMP,
    updated_at          TIMESTAMP
);

CREATE INDEX IF NOT EXISTS idx_crypto_withdrawals_status ON crypto_withdrawals(status);
CREATE INDEX IF NOT EXISTS idx_crypto_withdrawals_user ON crypto_withdrawals(user_id, created_at);
