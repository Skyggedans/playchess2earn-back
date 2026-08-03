-- The puzzle Glicko-2 ladder, its history graph, and the per-user running totals
-- behind the hub's stats block and day streak.
--
-- Deliberately a separate ladder rather than a (variant, speed) category in
-- user_ratings: RatingService.refreshHeadline sets User.rating from whichever
-- category has the most games, so a puzzle category living there would overwrite
-- a grinder's headline chess rating and leak into the players leaderboard's
-- default sort, its rating-range filters and PlayerStatsRepository's
-- max(rating) category aggregate. Only the dependency-free Glicko2 object is
-- reused.
--
-- The puzzle's own rating is never updated in return — the bank ships static
-- CC0 ratings and we do not run Lichess's crowd-calibration system.
--
-- Also created by Hibernate (ddl-auto=update); guarded + idempotent.

CREATE TABLE IF NOT EXISTS puzzle_ratings (
    id             BIGSERIAL        PRIMARY KEY,
    user_id        BIGINT           NOT NULL REFERENCES users(id),
    rating         DOUBLE PRECISION NOT NULL DEFAULT 1500,
    rd             DOUBLE PRECISION NOT NULL DEFAULT 350,
    volatility     DOUBLE PRECISION NOT NULL DEFAULT 0.06,
    puzzles_count  INTEGER          NOT NULL DEFAULT 0,
    peak           DOUBLE PRECISION NOT NULL DEFAULT 1500,
    last_played_at TIMESTAMP,
    created_at     TIMESTAMP,
    updated_at     TIMESTAMP,
    CONSTRAINT uq_puzzle_ratings_user UNIQUE (user_id)
);

-- Append-only snapshots for the rating graph. session_id/puzzle_id are plain
-- scalars, not FKs: a history row records something that happened, so pruning
-- either side must not cascade into the graph.
CREATE TABLE IF NOT EXISTS puzzle_rating_history (
    id         BIGSERIAL        PRIMARY KEY,
    user_id    BIGINT           NOT NULL REFERENCES users(id),
    rating     DOUBLE PRECISION NOT NULL,
    rd         DOUBLE PRECISION NOT NULL,
    volatility DOUBLE PRECISION NOT NULL,
    session_id VARCHAR(16)      NOT NULL,
    puzzle_id  BIGINT           NOT NULL,
    created_at TIMESTAMP,
    updated_at TIMESTAMP
);

CREATE INDEX IF NOT EXISTS idx_puzzle_rating_history_user
    ON puzzle_rating_history(user_id, created_at);

-- Running totals, maintained incrementally on every solve. The hub is the
-- feature's landing screen and would otherwise scan the whole attempts table on
-- every visit.
--
-- last_solved_on and last_free_on are DATEs, not timestamps, on purpose: the
-- streak rule is "a calendar day", not "24 hours", and the free daily puzzle
-- resets with the date rather than 24h after the last one.
CREATE TABLE IF NOT EXISTS puzzle_stats (
    id                BIGSERIAL      PRIMARY KEY,
    user_id           BIGINT         NOT NULL REFERENCES users(id),
    solved_count      INTEGER        NOT NULL DEFAULT 0,
    failed_count      INTEGER        NOT NULL DEFAULT 0,
    day_streak        INTEGER        NOT NULL DEFAULT 0,
    best_streak       INTEGER        NOT NULL DEFAULT 0,
    last_solved_on    DATE,
    last_free_on      DATE,
    paid_sessions     INTEGER        NOT NULL DEFAULT 0,
    paid_sessions_won INTEGER        NOT NULL DEFAULT 0,
    net_earned        NUMERIC(19, 2) NOT NULL DEFAULT 0,
    created_at        TIMESTAMP,
    updated_at        TIMESTAMP,
    CONSTRAINT uq_puzzle_stats_user UNIQUE (user_id)
);
