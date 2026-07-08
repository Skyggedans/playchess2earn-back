-- Push registration tokens (one row per device/browser). Registered by the
-- client after sign-in, removed on sign-out or when the transport reports a
-- token stale. Token is globally unique; re-registering refreshes owner/seen.
-- Also created by Hibernate (ddl-auto=update); guarded + idempotent.
CREATE TABLE IF NOT EXISTS device_tokens (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL REFERENCES users(id),
    token VARCHAR(512) NOT NULL UNIQUE,
    platform VARCHAR(255) NOT NULL
        CHECK (platform IN ('ANDROID', 'IOS', 'WEB')),
    last_seen_at TIMESTAMP NOT NULL DEFAULT now(),
    created_at TIMESTAMP,
    updated_at TIMESTAMP
);

CREATE INDEX IF NOT EXISTS idx_device_tokens_user ON device_tokens(user_id);
