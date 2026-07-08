-- Login sessions (one row per device/browser). Created at sign-in; the row id is
-- the `sid` embedded in that session's access + refresh tokens. Revocation is a
-- soft flag so a lingering refresh token can't recreate a deleted row and slip
-- past the revoke. Also created by Hibernate (ddl-auto=update); guarded + idempotent.
CREATE TABLE IF NOT EXISTS auth_sessions (
    id UUID PRIMARY KEY,
    user_id BIGINT NOT NULL REFERENCES users(id),
    device_name VARCHAR(255),
    user_agent VARCHAR(1024),
    ip_address VARCHAR(45),                       -- IPv6 max textual length
    revoked BOOLEAN NOT NULL DEFAULT false,
    last_active_at TIMESTAMP NOT NULL DEFAULT now(),
    created_at TIMESTAMP,
    updated_at TIMESTAMP
);

CREATE INDEX IF NOT EXISTS idx_auth_sessions_user ON auth_sessions(user_id);
