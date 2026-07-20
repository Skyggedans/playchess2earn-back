-- Crypto Stage 3 (sweep): the ETH gas-station step funds a deposit address with
-- native ETH before the ERC-20 transfer to the hot wallet can be signed; this
-- records that funding transaction so it is sent at most once per deposit.
--
-- Also added by Hibernate (ddl-auto=update); idempotent.

ALTER TABLE crypto_deposits ADD COLUMN IF NOT EXISTS gas_tx_hash VARCHAR(255);
