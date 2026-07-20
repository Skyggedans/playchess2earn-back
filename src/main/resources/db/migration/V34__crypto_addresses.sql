-- Crypto Stage 1: per-user deposit addresses. An address belongs to a network,
-- not a token (one ETH address takes both USDT and USDC), hence the
-- (user_id, network) uniqueness. (network, address) guards against a derivation
-- collision and doubles as the reverse-lookup index the deposit monitor uses.
--
-- Also created by Hibernate (ddl-auto=update); guarded + idempotent. The network
-- CHECK matches the Kotlin CryptoNetwork enum; adding a network later needs a
-- follow-up migration widening it (V21/V29 pattern).

CREATE TABLE IF NOT EXISTS crypto_addresses (
    id               BIGSERIAL    PRIMARY KEY,
    user_id          BIGINT       NOT NULL REFERENCES users(id),
    network          VARCHAR(255) NOT NULL CHECK (network IN ('ETH', 'TRX')),
    address          VARCHAR(64)  NOT NULL,
    derivation_index BIGINT       NOT NULL,
    derivation_path  VARCHAR(64)  NOT NULL,
    is_active        BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at       TIMESTAMP,
    updated_at       TIMESTAMP,
    CONSTRAINT uq_crypto_addresses_user_network    UNIQUE (user_id, network),
    CONSTRAINT uq_crypto_addresses_network_address UNIQUE (network, address)
);
