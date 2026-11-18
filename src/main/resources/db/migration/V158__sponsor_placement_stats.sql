-- Daily impressions and clicks per brand, placement and kind (EG-785). An
-- aggregate, not a log: one row per brand x placement x kind x day, opened by
-- the first beacon of the day and bumped in place by every later one through
-- INSERT ... ON CONFLICT DO UPDATE. Nothing about the viewer is stored; the
-- repeat filter lives in Redis and expires there.
--
-- No FK on sponsor_id, as sponsor_visits has none: a counter must never be
-- what stops a brand from being removed. The id is IDENTITY, so no sequence is
-- needed.
--
-- placement and kind are the entity's EnumType.STRING values. No CHECK on
-- either: the service drops any value it does not know before it writes, and
-- a CHECK here would be one more migration for every placement added.
--
-- A new table the entity SponsorPlacementStat maps; ddl-auto alone would leave
-- it to Hibernate, which FreshDatabaseMigrationTest refuses.
CREATE TABLE IF NOT EXISTS sponsor_placement_stats (
    id         BIGSERIAL PRIMARY KEY,
    sponsor_id BIGINT      NOT NULL,
    placement  VARCHAR(32) NOT NULL,
    kind       VARCHAR(16) NOT NULL,
    day        DATE        NOT NULL,
    total      BIGINT      NOT NULL DEFAULT 0,
    created_at TIMESTAMP,
    updated_at TIMESTAMP,
    CONSTRAINT uq_sponsor_placement_stats UNIQUE (sponsor_id, placement, kind, day)
);
