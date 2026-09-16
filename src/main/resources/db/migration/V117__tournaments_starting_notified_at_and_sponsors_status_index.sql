-- Two objects the entities declare that no migration ever created; on every
-- database so far Hibernate's `ddl-auto: update` added them at boot.
-- Declared here so a fresh database gets them from Flyway like everything else
-- (FreshDatabaseMigrationTest asks Hibernate to VALIDATE the migrated schema),
-- and a no-op wherever Hibernate got there first.
ALTER TABLE tournaments ADD COLUMN IF NOT EXISTS starting_notified_at TIMESTAMP(6) WITH TIME ZONE;

CREATE INDEX IF NOT EXISTS idx_sponsors_status ON sponsors (status, name);
