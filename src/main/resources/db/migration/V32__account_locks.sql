-- Account locks: an explicit, persisted access sanction. A GUILTY Tribunal
-- verdict on a lock-worthy case type (TribunalCaseType.lockPolicy) creates one.
-- A locked player can still log in and read their verdict -- the lockout screen
-- is the whole point; they cannot enter new games.
--
-- NOT derived from ReputationBand: reputation starts at 80 (users.reputation
-- DEFAULT 80, V27) and the harshest penalty is ENGINE_ASSISTANCE's -40, so no
-- verdict can reach the SUSPENDED floor of 30. A lock has to be decided, not
-- inferred. The band stays a label on the score; this is the sanction.
--
-- Deliberately its OWN table, not columns on `users`: User is not a Kotlin data
-- class and its `copy(...)` extension (user/User.kt) lists every column by hand,
-- twice. A lock column added there but missed in copy would be silently reset by
-- every existing user.copy(...) call -- including ReputationService, which runs
-- in the SAME transaction that creates the lock.
--
-- Also created by Hibernate (ddl-auto=update); guarded + idempotent, as V27.
-- `case_id` is a scalar tribunal reference with no FK -> no module cycle,
-- exactly as reputation_events.case_id (V27).
--
-- NB: no @Enumerated(STRING) column here. "Permanent" is `locked_until IS NULL`,
-- not a term enum, so there is NO CHECK constraint to widen later
-- (cf. V29__notifications_type_check_tribunal.sql, which exists because
-- ddl-auto=update does not widen one for you).

CREATE TABLE IF NOT EXISTS account_locks (
    id           BIGSERIAL PRIMARY KEY,
    user_id      BIGINT       NOT NULL REFERENCES users(id),
    reason       VARCHAR(255) NOT NULL,
    case_id      BIGINT,            -- tribunal case; scalar, no FK/entity ref -> no module cycle
    locked_at    TIMESTAMP    NOT NULL,
    locked_until TIMESTAMP,         -- NULL = permanent (lifted only by a successful appeal)
    lifted_at    TIMESTAMP,         -- NULL = never lifted; written by the future appeal flow
    lift_reason  VARCHAR(255),      -- free text, so lifting needs no enum and no CHECK to widen
    created_at   TIMESTAMP,
    updated_at   TIMESTAMP
);

-- True idempotency: re-resolving one case must never stack a second lock.
-- This is the only UNIQUE guard. It is deliberately NOT on (user_id) WHERE
-- lifted_at IS NULL: an EXPIRED timed lock still has lifted_at NULL, so such an
-- index would reject a legitimate later lock and roll back the whole verdict
-- transaction. One-standing-lock-per-user is a service-level policy
-- (AccountLockService.lock returns the existing lock) -- see AccountLockServiceTest.
CREATE UNIQUE INDEX IF NOT EXISTS uq_account_locks_case
    ON account_locks(case_id) WHERE case_id IS NOT NULL;

-- The hot path: "is this user locked right now" runs on every GET /user/@me and
-- every lobby write. Partial, because lifted rows are history and never queried.
CREATE INDEX IF NOT EXISTS idx_account_locks_user
    ON account_locks(user_id) WHERE lifted_at IS NULL;
