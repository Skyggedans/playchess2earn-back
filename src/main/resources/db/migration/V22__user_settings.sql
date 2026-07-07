-- Per-user product settings: game preferences, privacy and notification
-- channels. One row per user, created lazily with defaults on first read.
-- Also created by Hibernate (ddl-auto=update); guarded + idempotent.
CREATE TABLE IF NOT EXISTS user_settings (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL UNIQUE REFERENCES users(id),
    premove BOOLEAN NOT NULL DEFAULT TRUE,
    auto_queen BOOLEAN NOT NULL DEFAULT FALSE,
    confirm_resign BOOLEAN NOT NULL DEFAULT TRUE,
    move_sounds BOOLEAN NOT NULL DEFAULT TRUE,
    piece_set VARCHAR(255) NOT NULL DEFAULT 'CLASSIC'
        CHECK (piece_set IN ('CLASSIC', 'MODERN', 'WOOD')),
    board_theme VARCHAR(255) NOT NULL DEFAULT 'CLASSIC'
        CHECK (board_theme IN ('CLASSIC', 'WALNUT', 'EMERALD', 'MIDNIGHT')),
    challenge_policy VARCHAR(255) NOT NULL DEFAULT 'EVERYONE'
        CHECK (challenge_policy IN ('EVERYONE', 'FRIENDS', 'NOBODY')),
    message_policy VARCHAR(255) NOT NULL DEFAULT 'FRIENDS'
        CHECK (message_policy IN ('EVERYONE', 'FRIENDS', 'NOBODY')),
    online_visibility VARCHAR(255) NOT NULL DEFAULT 'FRIENDS'
        CHECK (online_visibility IN ('EVERYONE', 'FRIENDS', 'NOBODY')),
    show_ratings BOOLEAN NOT NULL DEFAULT TRUE,
    notify_your_move_push BOOLEAN NOT NULL DEFAULT TRUE,
    notify_your_move_email BOOLEAN NOT NULL DEFAULT FALSE,
    notify_friend_challenges_push BOOLEAN NOT NULL DEFAULT TRUE,
    notify_friend_challenges_email BOOLEAN NOT NULL DEFAULT FALSE,
    notify_tournament_starting_push BOOLEAN NOT NULL DEFAULT TRUE,
    notify_tournament_starting_email BOOLEAN NOT NULL DEFAULT TRUE,
    notify_pairings_push BOOLEAN NOT NULL DEFAULT TRUE,
    notify_pairings_email BOOLEAN NOT NULL DEFAULT FALSE,
    notify_stake_settled_push BOOLEAN NOT NULL DEFAULT TRUE,
    notify_stake_settled_email BOOLEAN NOT NULL DEFAULT TRUE,
    notify_deposits_withdrawals_push BOOLEAN NOT NULL DEFAULT TRUE,
    notify_deposits_withdrawals_email BOOLEAN NOT NULL DEFAULT TRUE,
    notify_tribunal_push BOOLEAN NOT NULL DEFAULT TRUE,
    notify_tribunal_email BOOLEAN NOT NULL DEFAULT TRUE,
    weekly_digest BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMP,
    updated_at TIMESTAMP
);

CREATE INDEX IF NOT EXISTS idx_user_settings_user ON user_settings(user_id);
