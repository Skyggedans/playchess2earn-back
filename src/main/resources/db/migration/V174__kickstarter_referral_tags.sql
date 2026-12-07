-- The Kickstarter campaign's referral side (EG-874).
--
-- A creator holds several tags (a base tag and one per platform); /r/{tag}
-- logs a click and redirects by the campaign's status; a "Notify me at launch"
-- sign-up keeps the first tag its subscriber arrived with. No FKs, as on
-- referral_visits: a click is logged against the tag text before anything is
-- joined, and none of these rows may stop an account or a creator from being
-- deleted.
--
-- No IP, user agent or cookie is stored anywhere here.

CREATE TABLE IF NOT EXISTS kickstarter_influencers (
    id         BIGSERIAL PRIMARY KEY,
    nickname   VARCHAR(60)  NOT NULL,
    email      VARCHAR(254) NOT NULL,
    status     VARCHAR(16)  NOT NULL CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED')),
    created_at TIMESTAMP,
    updated_at TIMESTAMP,
    CONSTRAINT uq_kickstarter_influencers_email UNIQUE (email)
);

CREATE TABLE IF NOT EXISTS kickstarter_ref_tags (
    id            BIGSERIAL PRIMARY KEY,
    tag           VARCHAR(64) NOT NULL,
    influencer_id BIGINT,
    platform      VARCHAR(16) CHECK (platform IN ('YOUTUBE', 'TIKTOK', 'INSTAGRAM', 'X', 'TELEGRAM')),
    created_at    TIMESTAMP,
    updated_at    TIMESTAMP,
    CONSTRAINT uq_kickstarter_ref_tags_tag UNIQUE (tag)
);

CREATE INDEX IF NOT EXISTS idx_kickstarter_ref_tags_influencer ON kickstarter_ref_tags (influencer_id);

-- The site's own outgoing links carry this one.
INSERT INTO kickstarter_ref_tags (tag, created_at, updated_at)
VALUES ('site', now(), now())
ON CONFLICT (tag) DO NOTHING;

CREATE TABLE IF NOT EXISTS kickstarter_ref_clicks (
    id          BIGSERIAL PRIMARY KEY,
    tag         VARCHAR(64)  NOT NULL,
    country     VARCHAR(2),
    device_type VARCHAR(16)  NOT NULL CHECK (device_type IN ('DESKTOP', 'MOBILE', 'TABLET', 'BOT', 'UNKNOWN')),
    referrer    VARCHAR(500),
    created_at  TIMESTAMP,
    updated_at  TIMESTAMP
);

CREATE INDEX IF NOT EXISTS idx_kickstarter_ref_clicks_tag ON kickstarter_ref_clicks (tag);

-- One row, id 1, typed in by the admin: Kickstarter has no API to read from.
CREATE TABLE IF NOT EXISTS kickstarter_campaign (
    id              BIGINT PRIMARY KEY,
    status          VARCHAR(16) NOT NULL CHECK (status IN ('PRELAUNCH', 'LIVE', 'FUNDED', 'ENDED')),
    kickstarter_url VARCHAR(500),
    goal_cents      BIGINT,
    pledged_cents   BIGINT,
    backers_count   INTEGER,
    created_at      TIMESTAMP,
    updated_at      TIMESTAMP
);

CREATE TABLE IF NOT EXISTS kickstarter_launch_subscriptions (
    id                 BIGSERIAL PRIMARY KEY,
    email              VARCHAR(254) NOT NULL,
    ref_tag            VARCHAR(64),
    confirm_token_hash VARCHAR(64)  NOT NULL,
    confirmed_at       TIMESTAMP,
    created_at         TIMESTAMP,
    updated_at         TIMESTAMP,
    CONSTRAINT uq_kickstarter_launch_subscriptions_email UNIQUE (email)
);

CREATE INDEX IF NOT EXISTS idx_kickstarter_launch_subscriptions_token ON kickstarter_launch_subscriptions (confirm_token_hash);
CREATE INDEX IF NOT EXISTS idx_kickstarter_launch_subscriptions_tag ON kickstarter_launch_subscriptions (ref_tag);
