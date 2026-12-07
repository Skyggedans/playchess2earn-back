-- The Kickstarter creator program (EG-875): the application's fields, the
-- channels it lists, the posts a creator adds, Kickstarter's per-tag results,
-- the pool's rules and the payouts settled by hand.
--
-- Nothing a payout needs is collected here: bank details and documents are
-- asked for later, outside these tables, and only from creators owed money.
-- Money is integer cents throughout.

DO $$
BEGIN
    IF to_regclass('public.kickstarter_influencers') IS NULL THEN
        RETURN;
    END IF;

    ALTER TABLE kickstarter_influencers
        ADD COLUMN IF NOT EXISTS display_name       VARCHAR(120),
        ADD COLUMN IF NOT EXISTS country            VARCHAR(2),
        ADD COLUMN IF NOT EXISTS content_language   VARCHAR(32),
        ADD COLUMN IF NOT EXISTS comment            VARCHAR(2000),
        ADD COLUMN IF NOT EXISTS confirm_token_hash VARCHAR(64),
        ADD COLUMN IF NOT EXISTS email_confirmed_at TIMESTAMP,
        ADD COLUMN IF NOT EXISTS agreed_at          TIMESTAMP,
        ADD COLUMN IF NOT EXISTS reviewed_at        TIMESTAMP;

    CREATE INDEX IF NOT EXISTS idx_kickstarter_influencers_token ON kickstarter_influencers (confirm_token_hash);
END $$;

DO $$
BEGIN
    IF to_regclass('public.kickstarter_campaign') IS NULL THEN
        RETURN;
    END IF;

    ALTER TABLE kickstarter_campaign
        ADD COLUMN IF NOT EXISTS collected_cents        BIGINT,
        ADD COLUMN IF NOT EXISTS pool_basis_points      INTEGER NOT NULL DEFAULT 200,
        ADD COLUMN IF NOT EXISTS payout_threshold_cents BIGINT  NOT NULL DEFAULT 0,
        ADD COLUMN IF NOT EXISTS exclude_minimum_tier   BOOLEAN NOT NULL DEFAULT FALSE;
END $$;

CREATE TABLE IF NOT EXISTS kickstarter_influencer_platforms (
    id            BIGSERIAL PRIMARY KEY,
    influencer_id BIGINT       NOT NULL,
    platform      VARCHAR(16)  NOT NULL CHECK (platform IN ('YOUTUBE', 'TIKTOK', 'INSTAGRAM', 'X', 'TELEGRAM', 'TWITCH', 'OTHER')),
    url           VARCHAR(500) NOT NULL,
    audience      BIGINT,
    created_at    TIMESTAMP,
    updated_at    TIMESTAMP
);

CREATE INDEX IF NOT EXISTS idx_kickstarter_influencer_platforms_influencer ON kickstarter_influencer_platforms (influencer_id);

CREATE TABLE IF NOT EXISTS kickstarter_publications (
    id            BIGSERIAL PRIMARY KEY,
    influencer_id BIGINT       NOT NULL,
    url           VARCHAR(500) NOT NULL,
    platform      VARCHAR(16)  NOT NULL CHECK (platform IN ('YOUTUBE', 'TIKTOK', 'INSTAGRAM', 'X', 'TELEGRAM', 'TWITCH', 'OTHER')),
    published_on  DATE         NOT NULL,
    verified      BOOLEAN      NOT NULL DEFAULT FALSE,
    created_at    TIMESTAMP,
    updated_at    TIMESTAMP
);

CREATE INDEX IF NOT EXISTS idx_kickstarter_publications_influencer ON kickstarter_publications (influencer_id);

CREATE TABLE IF NOT EXISTS kickstarter_tag_results (
    id               BIGSERIAL PRIMARY KEY,
    tag              VARCHAR(64) NOT NULL,
    pledges          INTEGER     NOT NULL,
    amount_cents     BIGINT      NOT NULL,
    dropped_pledges  INTEGER     NOT NULL DEFAULT 0,
    dropped_cents    BIGINT      NOT NULL DEFAULT 0,
    min_tier_pledges INTEGER     NOT NULL DEFAULT 0,
    min_tier_cents   BIGINT      NOT NULL DEFAULT 0,
    created_at       TIMESTAMP,
    updated_at       TIMESTAMP,
    CONSTRAINT uq_kickstarter_tag_results_tag UNIQUE (tag)
);

CREATE TABLE IF NOT EXISTS kickstarter_payouts (
    id            BIGSERIAL PRIMARY KEY,
    influencer_id BIGINT      NOT NULL,
    amount_cents  BIGINT      NOT NULL,
    status        VARCHAR(16) NOT NULL CHECK (status IN ('TO_PAY', 'PAID')),
    paid_on       DATE,
    method        VARCHAR(60),
    comment       VARCHAR(500),
    created_at    TIMESTAMP,
    updated_at    TIMESTAMP,
    CONSTRAINT uq_kickstarter_payouts_influencer UNIQUE (influencer_id)
);
