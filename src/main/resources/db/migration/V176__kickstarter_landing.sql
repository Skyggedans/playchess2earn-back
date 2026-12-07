-- The Kickstarter landing (EG-876): its editable text and poll, one vote per
-- account or email, the subscriber counter and embed switches, and a personal
-- ref tag per account for the Share button.

DO $$
BEGIN
    IF to_regclass('public.kickstarter_campaign') IS NULL THEN
        RETURN;
    END IF;

    ALTER TABLE kickstarter_campaign
        ADD COLUMN IF NOT EXISTS show_subscriber_count      BOOLEAN NOT NULL DEFAULT FALSE,
        ADD COLUMN IF NOT EXISTS subscriber_count_threshold BIGINT  NOT NULL DEFAULT 0,
        ADD COLUMN IF NOT EXISTS embed_enabled              BOOLEAN NOT NULL DEFAULT FALSE;
END $$;

DO $$
BEGIN
    IF to_regclass('public.kickstarter_ref_tags') IS NULL THEN
        RETURN;
    END IF;

    ALTER TABLE kickstarter_ref_tags ADD COLUMN IF NOT EXISTS user_id BIGINT;

    CREATE INDEX IF NOT EXISTS idx_kickstarter_ref_tags_user ON kickstarter_ref_tags (user_id);
END $$;

CREATE TABLE IF NOT EXISTS kickstarter_content (
    id                BIGINT PRIMARY KEY,
    faq_text          VARCHAR(20000),
    tiers_text        VARCHAR(10000),
    poll_question     VARCHAR(300),
    poll_options_text VARCHAR(2000),
    poll_open         BOOLEAN NOT NULL DEFAULT FALSE,
    created_at        TIMESTAMP,
    updated_at        TIMESTAMP
);

CREATE TABLE IF NOT EXISTS kickstarter_votes (
    id           BIGSERIAL PRIMARY KEY,
    poll_key     VARCHAR(64)  NOT NULL,
    voter_key    VARCHAR(280) NOT NULL,
    option_index INTEGER      NOT NULL,
    created_at   TIMESTAMP,
    updated_at   TIMESTAMP,
    CONSTRAINT uq_kickstarter_votes_voter UNIQUE (poll_key, voter_key)
);

CREATE INDEX IF NOT EXISTS idx_kickstarter_votes_poll ON kickstarter_votes (poll_key);
