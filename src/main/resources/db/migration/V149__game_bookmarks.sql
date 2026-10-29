-- The games a player marked to come back to (EG-655). A relation between a
-- player and a game, not a column on either: both players of a board bookmark
-- it independently, and a game's own row says nothing about who cares about it.
--
-- No FK on game_id, for the same reason seat_capture_consent has none on
-- lobby_id: a bookmark must never be what blocks or cascades a game delete.
-- The id is IDENTITY, so no sequence is needed, and the unique key on
-- (user_id, game_id) is also the only lookup there is -- "is this one of mine"
-- and "which of this page are mine" both read it left to right -- so no other
-- index is either.
--
-- A new table the entity GameBookmark maps; ddl-auto alone would leave it to
-- Hibernate, which FreshDatabaseMigrationTest refuses.
CREATE TABLE IF NOT EXISTS game_bookmarks (
    id         BIGSERIAL PRIMARY KEY,
    user_id    BIGINT      NOT NULL,
    game_id    VARCHAR(16) NOT NULL,
    created_at TIMESTAMP,
    updated_at TIMESTAMP,
    CONSTRAINT uq_game_bookmarks_user_game UNIQUE (user_id, game_id)
);
