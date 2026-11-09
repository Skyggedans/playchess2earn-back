-- A refresh token is spent by the refresh it buys (EG-693). The session keeps
-- the generation of the one refresh token it will still take; a spent one
-- presented again revokes the session. Existing rows start at 0, the
-- generation a sign-in hands out. Also created by Hibernate (ddl-auto=update);
-- guarded + idempotent.
ALTER TABLE auth_sessions ADD COLUMN IF NOT EXISTS refresh_generation INTEGER NOT NULL DEFAULT 0;
ALTER TABLE auth_sessions ADD COLUMN IF NOT EXISTS refreshed_at TIMESTAMP;
