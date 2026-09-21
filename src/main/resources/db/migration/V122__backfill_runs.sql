-- The journal of boot-time repairs: what each backfill, provisioning or import
-- run examined, changed (row by row, before and after) or failed on.
--
-- Until now every repair ran on every start and left one log line with a
-- count. A wrong candidate query would have rewritten rows on a deploy with
-- nothing to show for it and nothing to revert from. This table is the
-- "before" an operator can read back, and the dry run's only output.
--
-- Hibernate maps the entity with an AUTO id, so the sequence it expects is
-- created here too (INCREMENT BY 50, as the bootstrap callback does for the
-- tables it owns). Guarded and idempotent, like the rest.
CREATE TABLE IF NOT EXISTS backfill_runs (
    id            BIGSERIAL PRIMARY KEY,
    runner        VARCHAR(64)  NOT NULL,
    mode          VARCHAR(16)  NOT NULL,
    status        VARCHAR(16)  NOT NULL,
    started_at    TIMESTAMP    NOT NULL,
    finished_at   TIMESTAMP    NOT NULL,
    examined      INTEGER      NOT NULL,
    changed       INTEGER      NOT NULL,
    changes       JSONB        NOT NULL,
    error         TEXT,
    build_version VARCHAR(64),
    created_at    TIMESTAMP,
    updated_at    TIMESTAMP
);

CREATE SEQUENCE IF NOT EXISTS backfill_runs_seq START WITH 1 INCREMENT BY 50;

-- The operator's two questions: "what ran last?" (the latest runs, newest
-- first) and "what did this repair do over time?" (one runner's history).
CREATE INDEX IF NOT EXISTS idx_backfill_runs_started
    ON backfill_runs (started_at DESC);

CREATE INDEX IF NOT EXISTS idx_backfill_runs_runner_started
    ON backfill_runs (runner, started_at DESC);
