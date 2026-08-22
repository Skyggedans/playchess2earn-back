-- Deduplicated opens of a brand's page, and copies of its promo code.
--
-- WHY THIS EXISTS AND WHAT IT DELIBERATELY IS NOT
--
-- The design's sponsor dashboard shows "412k impressions" and a "3.1% CTR".
-- Neither ships. Nothing in this platform counts a render, so a rate has no
-- denominator, and building one would mean a per-row client beacon: trivially
-- inflatable, write-amplifying on every scroll, and needing a consent story the
-- product does not have. What ships instead is two things that genuinely
-- happened — somebody opened the page, somebody copied the code.
--
-- It is a *copy*, never a redemption. Redeeming happens at the merchant and we
-- cannot see it. Calling this column REDEMPTION would sell a brand a number
-- nobody measured, which is the one thing a paid dashboard must not do.
--
-- WHY THE UNIQUE KEY CARRIES A DAY
--
-- referral_visits dedups for ever, because a referral funnel stage happens
-- once. This feeds a per-day chart, and a lifetime key would flatten every bar
-- after the first to zero. The day is in the key on purpose.
--
-- visitor_key is a salted SHA-256 of IP + User-Agent — the same derivation
-- referral uses, so no raw PII is at rest and a repeat from one device
-- collapses onto the constraint. It is not an identity: two people behind one
-- NAT share a key. That is the accepted trade for a counter that gates nothing.
--
-- sponsor_id is a plain scalar with no foreign key: a visit is recorded before
-- the slug is resolved, and an unknown brand should cost a rejected insert
-- rather than a join.

CREATE TABLE IF NOT EXISTS sponsor_visits (
    id          BIGSERIAL    PRIMARY KEY,
    sponsor_id  BIGINT       NOT NULL,
    kind        VARCHAR(255) NOT NULL CHECK (kind IN ('PAGE', 'PERK_COPY')),
    visitor_key VARCHAR(255) NOT NULL,
    day         DATE         NOT NULL,
    created_at  TIMESTAMP,
    updated_at  TIMESTAMP,

    CONSTRAINT uq_sponsor_visits UNIQUE (sponsor_id, kind, visitor_key, day)
);

CREATE INDEX IF NOT EXISTS idx_sponsor_visits_sponsor
    ON sponsor_visits (sponsor_id, kind, day);
