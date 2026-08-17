-- Let a GUILTY CHAT_ABUSE verdict take the convicted message out of circulation.
--
-- Until now moderation removed nothing: the verdict muted the author and the
-- message stayed up, permanently and publicly readable without authentication,
-- so the outcome of a successful report was that the abuse remained and only
-- its author was affected.
--
-- Hidden, not deleted. The text is the evidence the panel judged and a case is
-- appealable, so the row stays and [hidden_by_case_id] records what to reverse.
--
-- ddl-auto would add both columns, but not the default on the existing rows nor
-- the partial index, and the NOT NULL would fail on a populated table without
-- the default.
DO $$
BEGIN
    IF to_regclass('public.chat_messages') IS NOT NULL THEN
        ALTER TABLE chat_messages
            ADD COLUMN IF NOT EXISTS hidden boolean NOT NULL DEFAULT false;

        ALTER TABLE chat_messages
            ADD COLUMN IF NOT EXISTS hidden_by_case_id bigint;

        -- Every history read filters on hidden = false. Partial, because the
        -- hidden rows are the rare ones and the index only has to keep them out.
        CREATE INDEX IF NOT EXISTS idx_chat_messages_hidden
            ON chat_messages (lobby_game_id, type, created_at)
            WHERE hidden = false;
    END IF;
END $$;
