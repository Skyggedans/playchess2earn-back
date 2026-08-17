-- One fair-play report per player per round.
--
-- Every measurement gets its own column rather than being folded into the score.
-- A moderator deciding whether to lock somebody's account has to see why, and a
-- single opaque number is not evidence; re-scoring old games after a threshold
-- change also needs the measurements, not the conclusions.
--
-- engine / engine_version / move_time_ms / model_version together are the
-- comparability key. Reports made by different engine builds, different think
-- times or a different model are never averaged together — an engine upgrade
-- shifts every match rate at once, and mixing the two sides of one would look
-- exactly like a player who suddenly got better.
--
-- `side` gets a CHECK because it is a genuinely closed two-value enum, matching
-- what Hibernate emits for @Enumerated(STRING) on a fresh database. `variant`
-- and `speed` do not: those grow, and ddl-auto=update only ever adds
-- constraints, never widens them.
--
-- Guarded and idempotent like every migration here: on a fresh database
-- Hibernate creates this table after Flyway has run.
CREATE TABLE IF NOT EXISTS fairplay_reports (
    game_id             VARCHAR(255)     NOT NULL,
    round_number        INTEGER          NOT NULL,
    side                VARCHAR(255)     NOT NULL,
    nickname            VARCHAR(255)     NOT NULL,
    user_id             BIGINT,
    variant             VARCHAR(255),
    speed               VARCHAR(255),
    staked              BOOLEAN          NOT NULL DEFAULT FALSE,
    stake               NUMERIC(19, 2),
    recorded            BOOLEAN          NOT NULL DEFAULT FALSE,

    engine              VARCHAR(255),
    engine_version      VARCHAR(255),
    move_time_ms        INTEGER,
    model_version       INTEGER          NOT NULL DEFAULT 0,

    total_plies         INTEGER          NOT NULL DEFAULT 0,
    scored_plies        INTEGER          NOT NULL DEFAULT 0,
    critical_plies      INTEGER          NOT NULL DEFAULT 0,

    think_time_rho      DOUBLE PRECISION,
    think_time_log_cv   DOUBLE PRECISION,
    inversion_rate      DOUBLE PRECISION,
    critical_match_rate DOUBLE PRECISION,
    overall_match_rate  DOUBLE PRECISION,
    expected_match_rate DOUBLE PRECISION,
    match_z             DOUBLE PRECISION,
    acpl                INTEGER,
    engine_accuracy     DOUBLE PRECISION,
    phase_acpl_cv       DOUBLE PRECISION,
    clock_degradation   DOUBLE PRECISION,
    baseline_games      INTEGER          NOT NULL DEFAULT 0,
    self_z              DOUBLE PRECISION,
    rating_z            DOUBLE PRECISION,
    rating              INTEGER,
    opponent_rating     INTEGER,

    s_timing            DOUBLE PRECISION,
    s_match             DOUBLE PRECISION,
    s_consistency       DOUBLE PRECISION,
    s_baseline          DOUBLE PRECISION,
    context_weight      DOUBLE PRECISION NOT NULL DEFAULT 1.0,

    risk                DOUBLE PRECISION,
    insufficient        BOOLEAN          NOT NULL DEFAULT TRUE,
    reason              VARCHAR(255),
    details_json        TEXT,

    created_at          TIMESTAMP,
    updated_at          TIMESTAMP,

    CONSTRAINT fairplay_reports_pkey PRIMARY KEY (game_id, round_number, side),
    CONSTRAINT fairplay_reports_side_check CHECK (side IN ('WHITE', 'BLACK'))
);

CREATE INDEX IF NOT EXISTS idx_fairplay_reports_nickname
    ON fairplay_reports (nickname, created_at);

-- The auto-detector's rolling window: one player's recent staked games.
CREATE INDEX IF NOT EXISTS idx_fairplay_reports_window
    ON fairplay_reports (nickname, staked, created_at);
