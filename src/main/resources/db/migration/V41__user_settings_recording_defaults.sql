-- Onboarding "Fair play" step lets a new player pre-set whether camera and screen
-- recording default to on when they create a staked game. Stored per-user; the
-- create-game flow reads these to pre-fill its recording toggle. Booleans, so no
-- CHECK-constraint widening is needed. Also created by Hibernate (ddl-auto=update).
ALTER TABLE user_settings
    ADD COLUMN IF NOT EXISTS record_camera_default BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN IF NOT EXISTS record_screen_default BOOLEAN NOT NULL DEFAULT FALSE;
