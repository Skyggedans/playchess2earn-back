-- What the collusion detectors noticed, one row per finding.
--
-- Every measurement gets its own column rather than being folded into a score,
-- for the same reason `fairplay_reports` is built that way: an admin ending
-- somebody's account has to see why, and re-judging after a threshold change
-- needs the measurements rather than the conclusions.
--
-- `model_version` is the comparability key. A finding made under one set of
-- thresholds is not the same claim as one made under another, so the unique
-- constraint includes it: bumping the version re-judges rather than overwrites,
-- and the two eras stay distinguishable.
--
-- No CHECK on `type` or `status`: both are expected to gain members as detectors
-- land, and ddl-auto only ever adds constraints, never widens them — the trap
-- that cost `notifications.type` six migrations.
CREATE TABLE IF NOT EXISTS collusion_findings (
    id                BIGSERIAL PRIMARY KEY,
    type              VARCHAR(255) NOT NULL,
    status            VARCHAR(255) NOT NULL,
    game_id           VARCHAR(255),
    round_number      INTEGER,
    side              VARCHAR(255),
    nickname          VARCHAR(255),
    user_id           BIGINT,
    opponent_nickname VARCHAR(255),
    staked            BOOLEAN          NOT NULL DEFAULT FALSE,
    stake             NUMERIC(19, 2),
    conceder_cp       INTEGER,
    conceder_mate     INTEGER,
    half_moves        INTEGER,
    concluded_by      VARCHAR(255),
    model_version     INTEGER          NOT NULL DEFAULT 0,
    reviewed_by       BIGINT,
    reviewed_at       TIMESTAMP,
    review_note       VARCHAR(255),
    created_at        TIMESTAMP,
    updated_at        TIMESTAMP,
    CONSTRAINT uq_collusion_findings_round
        UNIQUE (type, game_id, round_number, side, model_version)
);

CREATE INDEX IF NOT EXISTS idx_collusion_findings_status
    ON collusion_findings (status, created_at);

CREATE INDEX IF NOT EXISTS idx_collusion_findings_nickname
    ON collusion_findings (nickname, created_at);
