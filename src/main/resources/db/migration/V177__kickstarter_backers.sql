-- Kickstarter backers (EG-877): the imported backer report, pending account
-- links by mailed code, the badge each reward tier earns, and the badge an
-- account wears, kept on its row so every surface that maps a user shows it.
--
-- Email and amount never leave the admin; the wall reads only rows a backer
-- chose to show, under the name they chose.

DO $$
BEGIN
    IF to_regclass('public.users') IS NULL THEN
        RETURN;
    END IF;

    ALTER TABLE users
        ADD COLUMN IF NOT EXISTS backer_badge_label VARCHAR(60),
        ADD COLUMN IF NOT EXISTS backer_badge_icon  VARCHAR(32);
END $$;

CREATE TABLE IF NOT EXISTS kickstarter_backers (
    id             BIGSERIAL PRIMARY KEY,
    email          VARCHAR(254) NOT NULL,
    name           VARCHAR(200) NOT NULL,
    tier           VARCHAR(120) NOT NULL,
    amount_cents   BIGINT       NOT NULL,
    pledge_status  VARCHAR(40)  NOT NULL,
    active         BOOLEAN      NOT NULL,
    backed_at      TIMESTAMP,
    linked_user_id BIGINT,
    show_publicly  BOOLEAN      NOT NULL DEFAULT FALSE,
    public_name    VARCHAR(60),
    created_at     TIMESTAMP,
    updated_at     TIMESTAMP,
    CONSTRAINT uq_kickstarter_backers_email UNIQUE (email)
);

CREATE INDEX IF NOT EXISTS idx_kickstarter_backers_user ON kickstarter_backers (linked_user_id);

CREATE TABLE IF NOT EXISTS kickstarter_backer_link_codes (
    id         BIGSERIAL PRIMARY KEY,
    user_id    BIGINT      NOT NULL,
    backer_id  BIGINT      NOT NULL,
    code_hash  VARCHAR(64) NOT NULL,
    expires_at TIMESTAMP   NOT NULL,
    attempts   INTEGER     NOT NULL DEFAULT 0,
    created_at TIMESTAMP,
    updated_at TIMESTAMP,
    CONSTRAINT uq_kickstarter_backer_link_codes_user UNIQUE (user_id)
);

CREATE TABLE IF NOT EXISTS kickstarter_badge_tiers (
    id         BIGSERIAL PRIMARY KEY,
    tier       VARCHAR(120) NOT NULL,
    label      VARCHAR(60)  NOT NULL,
    icon       VARCHAR(32)  NOT NULL,
    rank       INTEGER      NOT NULL,
    created_at TIMESTAMP,
    updated_at TIMESTAMP,
    CONSTRAINT uq_kickstarter_badge_tiers_tier UNIQUE (tier)
);
