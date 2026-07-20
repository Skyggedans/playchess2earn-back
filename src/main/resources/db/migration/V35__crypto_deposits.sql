-- Crypto Stage 2: inbound deposits and per-network scan state.
--
-- crypto_deposits logs every detected inbound token transfer. The
-- (network, tx_hash, log_index) UNIQUE is the idempotency key — a re-scan or a
-- second app instance cannot double-insert the same Transfer log. amount is the
-- on-chain token amount NUMERIC(36,18); amount_usd is the USD value frozen at
-- detection NUMERIC(18,4). block_hash is stored now so a later reorg check needs
-- no migration.
--
-- Also created by Hibernate (ddl-auto=update); guarded + idempotent. Enum CHECKs
-- match the Kotlin enums; adding a value needs a follow-up widening migration
-- (V21/V29 pattern).

CREATE TABLE IF NOT EXISTS crypto_deposits (
    id             BIGSERIAL      PRIMARY KEY,
    user_id        BIGINT         NOT NULL REFERENCES users(id),
    address_id     BIGINT         NOT NULL REFERENCES crypto_addresses(id),
    network        VARCHAR(255)   NOT NULL CHECK (network IN ('ETH', 'TRX')),
    token          VARCHAR(255)   NOT NULL CHECK (token IN ('USDT', 'USDC')),
    tx_hash        VARCHAR(255)   NOT NULL,
    log_index      INTEGER        NOT NULL,
    from_address   VARCHAR(64),
    amount         NUMERIC(36, 18) NOT NULL,
    amount_usd     NUMERIC(18, 4)  NOT NULL,
    status         VARCHAR(255)   NOT NULL
        CHECK (status IN ('DETECTED', 'CONFIRMED', 'CREDITED', 'SWEEPING', 'SWEPT', 'FAILED')),
    confirmations  INTEGER        NOT NULL DEFAULT 0,
    block_number   BIGINT,
    block_hash     VARCHAR(66),
    sweep_tx_hash  VARCHAR(255),
    failure_reason VARCHAR(255),
    created_at     TIMESTAMP,
    updated_at     TIMESTAMP,
    CONSTRAINT uq_crypto_deposits_tx UNIQUE (network, tx_hash, log_index)
);

CREATE INDEX IF NOT EXISTS idx_crypto_deposits_status ON crypto_deposits(status);
CREATE INDEX IF NOT EXISTS idx_crypto_deposits_user ON crypto_deposits(user_id, created_at);

-- One row per network; the monitor upserts it each tick.
CREATE TABLE IF NOT EXISTS crypto_sync_state (
    id                   BIGSERIAL    PRIMARY KEY,
    network              VARCHAR(255) NOT NULL CHECK (network IN ('ETH', 'TRX')),
    last_processed_block BIGINT       NOT NULL,
    latest_known_block   BIGINT       NOT NULL,
    created_at           TIMESTAMP,
    updated_at           TIMESTAMP,
    CONSTRAINT uq_crypto_sync_state_network UNIQUE (network)
);
