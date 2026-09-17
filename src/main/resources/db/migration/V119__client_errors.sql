-- Errors the Flutter client reports about itself.
--
-- WHY A TABLE
--
-- The web build had no error reporting at all: Talker is a debug-only logger,
-- the release build's FlutterError handler is a no-op, and a provider failure,
-- a 5xx or a dropped STOMP socket left no trace anywhere but the player's own
-- console. The client now POSTs a small batch to /client-errors, and the
-- backend writes one row per report next to a WARN line and a counter. The
-- log line is what survives a database outage; this table is what an admin
-- can actually page through and group afterwards.
--
-- WHAT IS IN A ROW
--
-- kind, message, error type and the first lines of a stack trace; the matched
-- route PATTERN (/game/:id, never the concrete URL) and a redacted request
-- path for network failures; the build id and platform; and, server-side, the
-- verified principal, the first X-Forwarded-For hop and a truncated
-- User-Agent. Nothing the body CLAIMS about identity is stored: user_id is a
-- plain scalar with no foreign key (the auth_sessions / tournament_visits
-- shape), so a diagnostics row can never block a user delete.
--
-- WHY TEXT, AND WHY EVERY WIDTH IS SPELLED OUT
--
-- message and stack_trace are TEXT on the entity as well as here. Hibernate's
-- ddl-auto=update rewrites a column to the entity's type at boot, so a
-- migration saying TEXT against an unsized String would be narrowed to
-- varchar(255) on the first start — the drift auth_sessions.user_agent still
-- carries. Every other column's width matches the entity's @Column exactly
-- for the same reason.
--
-- RETENTION
--
-- Thirty days, swept in batches of 5000 on created_at — the first index is
-- that sweep's predicate. The second is the admin summary's group key. Ids
-- are BIGSERIAL and the entity uses IDENTITY, so there is no client_errors_seq
-- to add and the bootstrap callback's sequence count is untouched.
--
-- Guarded and idempotent; Hibernate creates the same table afterwards and
-- finds it already there.

CREATE TABLE IF NOT EXISTS client_errors (
    id           BIGSERIAL PRIMARY KEY,
    kind         VARCHAR(32)  NOT NULL,
    message      TEXT         NOT NULL,
    error_type   VARCHAR(255),
    stack_trace  TEXT,
    fingerprint  VARCHAR(16)  NOT NULL,
    source       VARCHAR(255),
    http_method  VARCHAR(16),
    http_status  INTEGER,
    route        VARCHAR(512),
    user_id      BIGINT,
    build_id     VARCHAR(64),
    platform     VARCHAR(64),
    user_agent   VARCHAR(255),
    ip_address   VARCHAR(45),
    occurred_at  TIMESTAMP(6),
    created_at   TIMESTAMP(6),
    updated_at   TIMESTAMP(6)
);

-- The retention sweep's predicate.
CREATE INDEX IF NOT EXISTS idx_client_errors_created_at
    ON client_errors (created_at);

-- The admin summary groups on the fingerprint inside a time window.
CREATE INDEX IF NOT EXISTS idx_client_errors_fingerprint
    ON client_errors (fingerprint, created_at);
