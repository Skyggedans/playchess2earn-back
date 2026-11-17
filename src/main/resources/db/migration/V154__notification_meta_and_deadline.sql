-- A notification row's second line and the moment its offer runs out (EG-761):
-- a tournament reminder names its prize fund and counts down to the start.
-- Both nullable — every row written before this has neither, and the client
-- draws neither. Also created by Hibernate (ddl-auto=update); guarded +
-- idempotent.
ALTER TABLE notifications ADD COLUMN IF NOT EXISTS meta VARCHAR(255);
ALTER TABLE notifications ADD COLUMN IF NOT EXISTS deadline_at TIMESTAMP(6) WITH TIME ZONE;
