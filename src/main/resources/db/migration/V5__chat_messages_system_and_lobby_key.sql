-- Support SYSTEM chat messages that predate the started Game (the waiting
-- phase, when only the lobby exists), and key every message on the stable
-- lobby/game id (Game shares the LobbyGame primary key via @MapsId).
DO $$
BEGIN
    IF to_regclass('public.chat_messages') IS NOT NULL THEN
        -- Stable room key, present even when game_id is null. Backfill from the
        -- existing association, then enforce NOT NULL.
        ALTER TABLE chat_messages ADD COLUMN IF NOT EXISTS lobby_game_id VARCHAR(255);

        UPDATE chat_messages
        SET lobby_game_id = game_id
        WHERE lobby_game_id IS NULL;

        ALTER TABLE chat_messages ALTER COLUMN lobby_game_id SET NOT NULL;

        -- A SYSTEM message can exist before the Game row, so the association is
        -- now optional.
        ALTER TABLE chat_messages ALTER COLUMN game_id DROP NOT NULL;

        CREATE INDEX IF NOT EXISTS idx_chat_messages_lobby_game_type_created
            ON chat_messages (lobby_game_id, type, created_at);
    END IF;
END $$;
