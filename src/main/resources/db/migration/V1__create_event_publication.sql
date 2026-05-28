-- Spring Modulith event publication outbox (JDBC backend).
-- Modulith also has self-initialization enabled (see application.yml), so
-- this migration is the belt-and-suspenders path: on a fresh DB Flyway
-- creates the table here, and if Flyway ever doesn't run (different env,
-- disabled, etc.) Modulith's own DDL bootstraps it instead.
-- All statements are idempotent so either order is fine.
CREATE TABLE IF NOT EXISTS event_publication (
    id               UUID PRIMARY KEY,
    listener_id      TEXT NOT NULL,
    event_type       TEXT NOT NULL,
    serialized_event TEXT NOT NULL,
    publication_date TIMESTAMP WITH TIME ZONE NOT NULL,
    completion_date  TIMESTAMP WITH TIME ZONE
);

-- Speeds up the republish-on-restart scan and the housekeeping that prunes
-- completed events (the AFTER_COMMIT listener pipeline reads this often).
CREATE INDEX IF NOT EXISTS idx_event_publication_incomplete
    ON event_publication (publication_date)
    WHERE completion_date IS NULL;
