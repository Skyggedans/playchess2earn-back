-- Which money this database has carried (EG-851).
--
-- One row, written by CryptoNetworkModeGuard on the first boot with a crypto
-- network on, and compared on every boot after: a database that has seen
-- testnet balances, addresses and block cursors refuses to boot as MAINNET,
-- and the reverse. No entity maps it; the guard reads it through JDBC.
CREATE TABLE IF NOT EXISTS crypto_network_marker (
    id            smallint    PRIMARY KEY CHECK (id = 1),
    mode          varchar(16) NOT NULL CHECK (mode IN ('TESTNET', 'MAINNET')),
    first_seen_at timestamptz NOT NULL DEFAULT now()
);
