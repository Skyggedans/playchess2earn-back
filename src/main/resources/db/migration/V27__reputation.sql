-- Public 0–100 reputation (trust) score. A headline column on the users row
-- (mirrors users.rating), plus an immutable per-user event log that powers the
-- profile Reputation tab's history and its derived 12-month trend.
--
-- Also created by Hibernate (ddl-auto=update); guarded + idempotent. The range
-- CHECK enforces the service-layer clamp at the DB level. The source CHECK
-- matches the small, stable enum Hibernate itself generates for the column, so
-- a Flyway- vs Hibernate-created table does not drift.

ALTER TABLE users ADD COLUMN IF NOT EXISTS reputation INTEGER NOT NULL DEFAULT 80;
ALTER TABLE users DROP CONSTRAINT IF EXISTS users_reputation_check;
ALTER TABLE users ADD CONSTRAINT users_reputation_check CHECK (reputation BETWEEN 0 AND 100);

CREATE TABLE IF NOT EXISTS reputation_events (
    id         BIGSERIAL PRIMARY KEY,
    user_id    BIGINT       NOT NULL REFERENCES users(id),
    delta      INTEGER      NOT NULL,
    reason     VARCHAR(255) NOT NULL,
    source     VARCHAR(255) NOT NULL CHECK (source IN ('AUTO', 'TRIBUNAL', 'SYSTEM')),
    case_id    BIGINT,            -- future tribunal case reference (nullable now)
    game_id    VARCHAR(255),      -- scalar, no FK/entity ref -> no module cycle
    created_at TIMESTAMP,
    updated_at TIMESTAMP
);

CREATE INDEX IF NOT EXISTS idx_reputation_events_user
    ON reputation_events(user_id, created_at);
