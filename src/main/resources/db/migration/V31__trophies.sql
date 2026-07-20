-- Per-user, per-trophy progress for the profile Trophies tab.
--
-- Stores only `have` — the accumulator that is expensive to derive (win streaks
-- and night-owl counts are full scans of a player's game history, and profiles
-- are publicly crawled via sitemap-profiles.xml). Tiers, XP, rarity and locks
-- are *rules*: they live in TrophyCatalog, so retuning a target needs no
-- migration and leaves no stale rows. This mirrors the split the codebase
-- already makes — users.reputation is stored while ReputationBand.of(score) is
-- derived; user_ratings.peak is stored while the history stays the source.
--
-- Also created by Hibernate (ddl-auto=update); guarded + idempotent so a
-- Flyway- vs Hibernate-created table does not drift.
--
-- trophy_key deliberately carries NO CHECK constraint, following V16's call for
-- variant/speed: TrophyKey is a growing enum written exclusively from Kotlin,
-- and V16 documents what a CHECK on one costs — notifications.type needed six
-- migrations (V13/14/15/20/21/29) purely to widen it.
--
-- uq_trophy_progress is also the read path's access path: the read is "every
-- row for this user", and the constraint's index leads with user_id, so no
-- separate index on user_id is needed.

CREATE TABLE IF NOT EXISTS trophy_progress (
    id          BIGSERIAL PRIMARY KEY,
    user_id     BIGINT       NOT NULL REFERENCES users(id),
    trophy_key  VARCHAR(255) NOT NULL,
    have        BIGINT       NOT NULL DEFAULT 0,
    -- Nickname of the opponent faced most; only RIVALRY populates it.
    rival       VARCHAR(255),
    -- Per-user lock (today only JUROR's MODERATOR_ONLY). Measured state, like
    -- `rival` — not to be confused with the catalog's static locks, which are
    -- rules and are merged in at read time. No CHECK, same reasoning as
    -- trophy_key.
    lock_reason VARCHAR(255),
    -- Freshness marker, deliberately not AbstractEntity.updated_at: a recompute
    -- that finds no change would not bump updated_at, so the row would recompute
    -- on every read forever. NULL = stale (a finished game marks it so).
    computed_at TIMESTAMP,
    created_at  TIMESTAMP,
    updated_at  TIMESTAMP,
    CONSTRAINT uq_trophy_progress UNIQUE (user_id, trophy_key)
);

-- Good Sport counts a player's own in-game messages. Postgres does not index
-- foreign keys automatically, so without this every recompute is a full scan of
-- chat_messages.
CREATE INDEX IF NOT EXISTS idx_chat_messages_from_user
    ON chat_messages(from_user_id);
