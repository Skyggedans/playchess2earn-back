-- Off-chain USD balance ledger backing MoneyService. user_balances is the one
-- mutable-money row per user (carries a version column for JPA @Version
-- optimistic locking — the only @Version in the schema); balance_transactions is
-- the append-only journal of every movement, the audit trail history and
-- reconciliation rebuild from.
--
-- Also created by Hibernate (ddl-auto=update); guarded + idempotent. The `type`
-- CHECK matches the Kotlin BalanceTxType enum (and the enum CHECK Hibernate
-- itself generates) so a Flyway- vs Hibernate-created table does not drift.
-- Adding a BalanceTxType value later needs a follow-up migration that DROPs and
-- re-ADDs this CHECK with the full set (V21/V29 pattern) — ddl-auto will not.
--
-- currency is a free VARCHAR ('USD' only today) with no CHECK on purpose: a new
-- currency should not force a CHECK-widening migration.

CREATE TABLE IF NOT EXISTS user_balances (
    id               BIGSERIAL     PRIMARY KEY,
    user_id          BIGINT        NOT NULL REFERENCES users(id),
    currency         VARCHAR(16)   NOT NULL DEFAULT 'USD',
    available_amount NUMERIC(19, 2) NOT NULL DEFAULT 0,
    pending_amount   NUMERIC(19, 2) NOT NULL DEFAULT 0,
    version          BIGINT        NOT NULL DEFAULT 0,
    created_at       TIMESTAMP,
    updated_at       TIMESTAMP,
    CONSTRAINT uq_user_balances_user_currency UNIQUE (user_id, currency)
);

-- Append-only journal. amount is the signed change to available_amount
-- (+credit / −debit); balance_after snapshots available after apply.
-- reference_type/reference_id is a polymorphic link to the cause; reference_id is
-- VARCHAR because it carries both Long crypto ids and String lobby/game ids.
-- No unique on (reference_type, reference_id, type): reserves are additive (a
-- bet and a priority commission both reference one lobby id).
CREATE TABLE IF NOT EXISTS balance_transactions (
    id             BIGSERIAL     PRIMARY KEY,
    user_id        BIGINT        NOT NULL REFERENCES users(id),
    currency       VARCHAR(16)   NOT NULL DEFAULT 'USD',
    type           VARCHAR(255)  NOT NULL CHECK (type IN (
                       'CRYPTO_DEPOSIT', 'CRYPTO_WITHDRAWAL', 'FIAT_DEPOSIT', 'FIAT_WITHDRAWAL',
                       'GAME_RESERVE', 'GAME_RESERVE_RELEASE', 'GAME_WIN', 'GAME_LOSS',
                       'COMMISSION', 'ADJUSTMENT')),
    amount         NUMERIC(19, 2) NOT NULL,
    balance_after  NUMERIC(19, 2) NOT NULL,
    reference_type VARCHAR(64),
    reference_id   VARCHAR(255),
    created_at     TIMESTAMP,
    updated_at     TIMESTAMP
);

CREATE INDEX IF NOT EXISTS idx_balance_transactions_user ON balance_transactions(user_id, created_at);
CREATE INDEX IF NOT EXISTS idx_balance_transactions_reference ON balance_transactions(reference_type, reference_id);
