-- New "Friends & social" notification category: push/email switches for
-- friendship-request/accept/remove/decline and follow notifications, which
-- previously had no matching row in the Settings → Notifications matrix.
-- Booleans, so no CHECK-constraint widening is needed.
ALTER TABLE user_settings
    ADD COLUMN IF NOT EXISTS notify_friends_social_push BOOLEAN NOT NULL DEFAULT TRUE,
    ADD COLUMN IF NOT EXISTS notify_friends_social_email BOOLEAN NOT NULL DEFAULT FALSE;
