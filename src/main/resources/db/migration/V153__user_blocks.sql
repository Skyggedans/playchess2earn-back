-- The players a player has blocked (EG-734). One row per pair and direction,
-- written once and never updated: the only edit a block has is being removed.
--
-- No FK on either id, for the same reason game_bookmarks has none on game_id:
-- a block must never be what stops an account from being deleted, and one left
-- behind by a deleted account matches nobody. The id is IDENTITY, so no
-- sequence is needed.
--
-- The unique key on (blocker_id, blocked_id) answers "has A blocked B" and
-- "whom has A blocked". The second index answers the same question the other
-- way round, which every direct message, friend request and challenge asks.
--
-- A new table the entity UserBlock maps; ddl-auto alone would leave it to
-- Hibernate, which FreshDatabaseMigrationTest refuses.
CREATE TABLE IF NOT EXISTS user_blocks (
    id         BIGSERIAL PRIMARY KEY,
    blocker_id BIGINT NOT NULL,
    blocked_id BIGINT NOT NULL,
    created_at TIMESTAMP,
    updated_at TIMESTAMP,
    CONSTRAINT uq_user_blocks_blocker_blocked UNIQUE (blocker_id, blocked_id)
);

CREATE INDEX IF NOT EXISTS idx_user_blocks_blocked ON user_blocks (blocked_id, blocker_id);
