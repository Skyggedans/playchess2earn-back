-- Responsible gaming: the limits a player sets for themselves, the 24-hour wait
-- on loosening one, and the timeouts and self-exclusions they can start.
--
-- WHY THREE TABLES
--
-- `responsible_limits` is the hot path. Every staked action and every deposit
-- asks it a question, so the six caps in force are one indexed row read.
-- A NULL cap means "No limit" — not a sentinel like -1 or a very large number,
-- which would leak into the wire, into every sum and into every comparison.
-- Every cap starts NULL, so the feature is opt-in: shipping it with the design's
-- example values would silently cap every existing account on deploy day.
-- Each cap carries its own *_set_at, because the screen prints "set by you on
-- Jun 2" per field and a row-level updated_at cannot answer that.
--
-- `responsible_limit_changes` is the pending-raise queue and the audit trail at
-- once. A row per field rather than a JSON blob, because the screen cancels
-- fields independently, because a PARTIAL unique index is the only way to make
-- "one pending raise per field" true at this level, and because a regulator
-- asking when a player raised their deposit cap should get a row. A LOWERING
-- writes a row too (effective_at = requested_at, applied_at already set), so
-- "pending" is exactly applied_at IS NULL AND cancelled_at IS NULL.
--
-- `responsible_breaks` holds timeouts and self-exclusions together: the same
-- shape with different consequences, read by one query, mutually exclusive on
-- screen, and the de-escalation link literally turns one into the other.
-- account_locks already proves a single table carries "permanent = NULL term".
--
-- WHY NO "EXPIRED" COLUMN AND NO SWEEPER
--
-- A raise takes effect the moment effective_at passes, and a timeout stops
-- binding the moment ends_at does — both computed on read, the way
-- AccountLock.isInForce does it. There is no window in which a run-out term
-- still blocks, and no write on a read path. Writing applied_at is tidying, and
-- the notice schedule doing it is not what makes the raise take effect.
--
-- A self-exclusion deliberately does NOT stop on its own: past ends_at it stays
-- in force until reopen_effective_at passes, which is set only when the player
-- asks to come back. That is the promise the dialog makes.
--
-- payout_withdrawal_id is a plain scalar with no foreign key, so `responsible`
-- stays free of `crypto` at the database level too — the same reasoning
-- account_locks.case_id gives for not referencing tribunal_cases.
--
-- Also created by Hibernate (ddl-auto=update), which runs after Flyway; the
-- CHECK constraints and the partial index are what it cannot express. Guarded
-- and idempotent throughout. Adding an enum value needs a follow-up widening
-- migration (the V21/V29 DROP + re-ADD pattern).

CREATE TABLE IF NOT EXISTS responsible_limits (
    id                        BIGSERIAL      PRIMARY KEY,
    user_id                   BIGINT         NOT NULL REFERENCES users(id),

    deposit_daily_usd         NUMERIC(18, 2) CHECK (deposit_daily_usd   > 0),
    deposit_weekly_usd        NUMERIC(18, 2) CHECK (deposit_weekly_usd  > 0),
    deposit_monthly_usd       NUMERIC(18, 2) CHECK (deposit_monthly_usd > 0),
    stake_per_game_usd        NUMERIC(18, 2) CHECK (stake_per_game_usd  > 0),
    loss_daily_usd            NUMERIC(18, 2) CHECK (loss_daily_usd      > 0),
    loss_weekly_usd           NUMERIC(18, 2) CHECK (loss_weekly_usd     > 0),

    deposit_daily_set_at      TIMESTAMP,
    deposit_weekly_set_at     TIMESTAMP,
    deposit_monthly_set_at    TIMESTAMP,
    stake_per_game_set_at     TIMESTAMP,
    loss_daily_set_at         TIMESTAMP,
    loss_weekly_set_at        TIMESTAMP,

    -- NULL = Off. Values are validated against the offered ladder in the
    -- service; a CHECK here would have to change with every product tweak.
    reality_check_minutes     INT            CHECK (reality_check_minutes > 0),

    created_at                TIMESTAMP,
    updated_at                TIMESTAMP,

    CONSTRAINT uq_responsible_limits_user UNIQUE (user_id)
);

CREATE TABLE IF NOT EXISTS responsible_limit_changes (
    id           BIGSERIAL      PRIMARY KEY,
    user_id      BIGINT         NOT NULL REFERENCES users(id),
    field        VARCHAR(255)   NOT NULL
        CHECK (field IN ('DEPOSIT_DAILY', 'DEPOSIT_WEEKLY', 'DEPOSIT_MONTHLY',
                         'STAKE_PER_GAME', 'LOSS_DAILY', 'LOSS_WEEKLY')),
    -- NULL on either side means "No limit"; the from/to pair is the audit trail.
    from_usd     NUMERIC(18, 2),
    to_usd       NUMERIC(18, 2),
    requested_at TIMESTAMP      NOT NULL,
    effective_at TIMESTAMP      NOT NULL,
    applied_at   TIMESTAMP,
    cancelled_at TIMESTAMP,
    created_at   TIMESTAMP,
    updated_at   TIMESTAMP
);

CREATE INDEX IF NOT EXISTS idx_responsible_limit_changes_user
    ON responsible_limit_changes (user_id, field);

-- At most one raise waiting per field. The service cancels the standing one
-- before filing a new one; this is the backstop that makes it true under a
-- double submit.
CREATE UNIQUE INDEX IF NOT EXISTS uq_responsible_limit_changes_pending
    ON responsible_limit_changes (user_id, field)
    WHERE applied_at IS NULL AND cancelled_at IS NULL;

-- The notice schedule's only query.
CREATE INDEX IF NOT EXISTS idx_responsible_limit_changes_due
    ON responsible_limit_changes (effective_at)
    WHERE applied_at IS NULL AND cancelled_at IS NULL;

CREATE TABLE IF NOT EXISTS responsible_breaks (
    id                   BIGSERIAL      PRIMARY KEY,
    user_id              BIGINT         NOT NULL REFERENCES users(id),
    kind                 VARCHAR(255)   NOT NULL
        CHECK (kind IN ('TIMEOUT', 'SELF_EXCLUSION')),
    started_at           TIMESTAMP      NOT NULL,
    -- NULL = permanent, and only a self-exclusion may be permanent: a timeout
    -- that never ends is a self-exclusion wearing the gentler word.
    ends_at              TIMESTAMP,
    reopen_requested_at  TIMESTAMP,
    reopen_effective_at  TIMESTAMP,
    payout_state         VARCHAR(255)
        CHECK (payout_state IN ('PENDING', 'FILED', 'NO_DESTINATION',
                                'BELOW_MINIMUM', 'NOTHING_TO_PAY')),
    payout_withdrawal_id BIGINT,
    payout_amount_usd    NUMERIC(18, 2),
    ended_notified_at    TIMESTAMP,
    created_at           TIMESTAMP,
    updated_at           TIMESTAMP,

    CONSTRAINT ck_responsible_breaks_timeout_ends
        CHECK (ends_at IS NOT NULL OR kind = 'SELF_EXCLUSION')
);

CREATE INDEX IF NOT EXISTS idx_responsible_breaks_user
    ON responsible_breaks (user_id, started_at);
