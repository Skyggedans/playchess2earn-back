-- The one-time code that authorises a withdrawal.
--
-- Postgres rather than Redis, and deliberately: ChatRateLimiter states in
-- writing that failing open is "the opposite trade to the one a payout path
-- should make". A cache outage must neither silently pass a withdrawal through
-- nor silently stop every one, and the connection the withdrawal itself needs is
-- the right place to keep its permission slip. The row is also an audit
-- artefact -- a code was issued, for this much, at this time -- which a key with
-- a TTL is not.
--
-- Neither the code nor the destination is stored. code_hash is BCrypt: six
-- digits is twenty bits, so an unsalted digest of one is a lookup table and a
-- database dump would hand over every live code. request_hash is a SHA-256 of
-- the tuple the code authorises, so a second plaintext copy of a payout address
-- never has to exist.
--
-- Also created by Hibernate (ddl-auto=update), except the partial unique index,
-- which it cannot express. Guarded and idempotent.

CREATE TABLE IF NOT EXISTS crypto_withdrawal_confirmations (
    id           BIGSERIAL      PRIMARY KEY,
    user_id      BIGINT         NOT NULL REFERENCES users(id),
    -- BCrypt, 60 characters. Never the code itself.
    code_hash    VARCHAR(72)    NOT NULL,
    -- SHA-256 hex of network|token|normalised address|normalised amount.
    request_hash VARCHAR(64)    NOT NULL,
    -- For the audit trail only; nothing reads it to decide anything.
    amount_usd   NUMERIC(18, 4) NOT NULL,
    expires_at   TIMESTAMP      NOT NULL,
    attempts     INTEGER        NOT NULL DEFAULT 0,
    consumed_at  TIMESTAMP,
    created_at   TIMESTAMP,
    updated_at   TIMESTAMP
);

-- One live challenge per account. A second request supersedes the first by
-- consuming it, and this index is what makes that true under two concurrent
-- sends rather than only in the happy path.
CREATE UNIQUE INDEX IF NOT EXISTS uq_crypto_withdrawal_confirmations_live
    ON crypto_withdrawal_confirmations (user_id) WHERE consumed_at IS NULL;

-- The resend throttle counts rows in a window; the purge deletes old ones.
CREATE INDEX IF NOT EXISTS idx_crypto_withdrawal_confirmations_user
    ON crypto_withdrawal_confirmations (user_id, created_at);
