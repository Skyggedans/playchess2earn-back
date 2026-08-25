-- When the platform was deliberately unavailable.
--
-- WHY A TABLE AND NOT A FLAG
--
-- Two different questions are asked of maintenance state, and only one of them
-- a boolean can answer.
--
--   "Are we down right now?"  -- a flag answers this, and MAINTENANCE_ENABLED
--                                already does. It is bound at startup, so it is
--                                the one that still works when the database is
--                                the thing being worked on.
--
--   "Was the platform down while this game sat still?"  -- asked hours later by
--                                the stale-game sweep, and answerable only by a
--                                record with a start and an end.
--
-- The second question is not academic. The sweep voids any game idle for 24
-- hours and docks the reputation of whichever side happens to be on move. A
-- 25-hour outage would therefore void every live game on the platform and blame
-- a player for each one. With this table the sweep can tell that the silence
-- was ours.
--
-- WHY ends_at AND ended_at BOTH
--
-- ends_at is a promise to visitors ("back at 06:30") and is routinely wrong.
-- ended_at is what happened. Every query trusts ended_at; only the wall reads
-- ends_at, and only to show it.
--
-- AT MOST ONE OPEN WINDOW
--
-- Two overlapping open records would make "was it down then?" ambiguous, and
-- there is only one platform. The service refuses to open a second; the partial
-- unique index below is what makes that true under concurrency rather than only
-- in the happy path.
--
-- Guarded and idempotent; Hibernate creates the same table afterwards and finds
-- it already there.

CREATE TABLE IF NOT EXISTS maintenance_windows (
    id         BIGSERIAL PRIMARY KEY,
    started_at TIMESTAMP    NOT NULL,
    ends_at    TIMESTAMP,
    ended_at   TIMESTAMP,
    note       VARCHAR(500),
    opened_by  VARCHAR(255),
    created_at TIMESTAMP,
    updated_at TIMESTAMP,

    -- A window cannot finish before it started.
    CONSTRAINT ck_maintenance_windows_order CHECK (ended_at IS NULL OR ended_at >= started_at)
);

-- One open window at a time, enforced rather than merely intended.
CREATE UNIQUE INDEX IF NOT EXISTS uq_maintenance_windows_open
    ON maintenance_windows ((ended_at IS NULL)) WHERE ended_at IS NULL;

-- The overlap query the stale sweep runs: bounded by started_at, filtered on ended_at.
CREATE INDEX IF NOT EXISTS idx_maintenance_windows_span
    ON maintenance_windows (started_at, ended_at);
