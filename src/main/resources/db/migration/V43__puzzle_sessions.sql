-- Puzzle sessions: one run of puzzles by one or more players under a single set
-- of money terms, the seats in it, and the individual puzzles served.
--
-- Everything that decides an outcome lives server-side here: the clock
-- (started_at/deadline_at), the terms (stake, rake_bps, target_solves,
-- multiplier_bps) and the settlement marker (settled_at). settled_at plus
-- MoneyService's own "no escrow left" guard is what makes settlement idempotent
-- across a retry or a second node.
--
-- The four enum columns (mode, status, outcome, result) deliberately carry NO
-- CHECK constraint, following V16's call for variant/speed and V31's for
-- trophy_key: these enums are expected to grow, are written exclusively from
-- Kotlin, and notifications.type needed six migrations (V13/V14/V15/V20/V21/V29)
-- purely to widen its CHECK. balance_transactions.type is the counter-example —
-- it is a closed set and does carry one.
--
-- Also created by Hibernate (ddl-auto=update); guarded + idempotent.

CREATE TABLE IF NOT EXISTS puzzle_sessions (
    id              VARCHAR(16)    PRIMARY KEY,
    mode            VARCHAR(255)   NOT NULL,
    status          VARCHAR(255)   NOT NULL,
    stake           NUMERIC(19, 2) NOT NULL DEFAULT 0,
    rake_bps        INTEGER        NOT NULL DEFAULT 0,
    pot             NUMERIC(19, 2) NOT NULL DEFAULT 0,
    seats           INTEGER        NOT NULL DEFAULT 1,
    duration_secs   INTEGER,
    target_solves   INTEGER,
    multiplier_bps  INTEGER,
    rating_band_min INTEGER,
    rating_band_max INTEGER,
    started_at      TIMESTAMP,
    deadline_at     TIMESTAMP,
    finished_at     TIMESTAMP,
    settled_at      TIMESTAMP,
    created_at      TIMESTAMP,
    updated_at      TIMESTAMP
);

-- The deadline sweeper scans live sessions whose clock has run out.
CREATE INDEX IF NOT EXISTS idx_puzzle_sessions_deadline ON puzzle_sessions(status, deadline_at);

CREATE TABLE IF NOT EXISTS puzzle_session_players (
    id             BIGSERIAL      PRIMARY KEY,
    session_id     VARCHAR(16)    NOT NULL REFERENCES puzzle_sessions(id),
    user_id        BIGINT         NOT NULL REFERENCES users(id),
    seat           INTEGER        NOT NULL DEFAULT 0,
    score          INTEGER        NOT NULL DEFAULT 0,
    solved         INTEGER        NOT NULL DEFAULT 0,
    misses         INTEGER        NOT NULL DEFAULT 0,
    combo          INTEGER        NOT NULL DEFAULT 0,
    hints_used     INTEGER        NOT NULL DEFAULT 0,
    place          INTEGER,
    outcome        VARCHAR(255)   NOT NULL DEFAULT 'PENDING',
    payout         NUMERIC(19, 2) NOT NULL DEFAULT 0,
    rating_before  DOUBLE PRECISION,
    rating_after   DOUBLE PRECISION,
    finished_at    TIMESTAMP,
    created_at     TIMESTAMP,
    updated_at     TIMESTAMP,
    CONSTRAINT uq_puzzle_session_players UNIQUE (session_id, user_id)
);

-- Backs both the leaderboard aggregate and "my recent sessions".
CREATE INDEX IF NOT EXISTS idx_puzzle_session_players_user
    ON puzzle_session_players(user_id, created_at);

-- One served puzzle. ply is the index into the solution the solver must play
-- next; a submit asserts (result = 'PENDING' AND ply = :ply), which is what makes
-- a replayed or duplicated request find an already-advanced attempt rather than
-- scoring twice. served_at is the sole basis for timing — a client-reported
-- elapsed time is telemetry, never score.
CREATE TABLE IF NOT EXISTS puzzle_attempts (
    id          BIGSERIAL    PRIMARY KEY,
    player_id   BIGINT       NOT NULL REFERENCES puzzle_session_players(id),
    puzzle_id   BIGINT       NOT NULL REFERENCES puzzles(id),
    user_id     BIGINT       NOT NULL REFERENCES users(id),
    ordinal     INTEGER      NOT NULL,
    ply         INTEGER      NOT NULL DEFAULT 0,
    wrong_moves INTEGER      NOT NULL DEFAULT 0,
    hint_used   BOOLEAN      NOT NULL DEFAULT FALSE,
    result      VARCHAR(255) NOT NULL DEFAULT 'PENDING',
    points      INTEGER      NOT NULL DEFAULT 0,
    served_at   TIMESTAMP    NOT NULL,
    settled_at  TIMESTAMP,
    elapsed_ms  BIGINT,
    created_at  TIMESTAMP,
    updated_at  TIMESTAMP,
    CONSTRAINT uq_puzzle_attempts_ordinal UNIQUE (player_id, ordinal)
);

-- The authoritative "never re-serve a puzzle to this user" lookup. The Redis
-- seen-set in front of it is only a freshness heuristic; a cache flush must not
-- let a known position come back around and be re-rated.
CREATE INDEX IF NOT EXISTS idx_puzzle_attempts_user_puzzle
    ON puzzle_attempts(user_id, puzzle_id);
