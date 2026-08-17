-- Reporting one message, as opposed to reporting a game.
--
-- Not folded into `complaints`: that table is keyed on a game and its service
-- requires both parties to have played it, which is false the moment a
-- spectator reports somebody in an arena room. The evidence here is one
-- chat_messages row, not a board to replay.
--
-- ddl-auto would create the table but not the unique index, which is the part
-- that matters: the service's duplicate check cannot see a concurrent second
-- click, and the index can.
DO $$
BEGIN
    CREATE TABLE IF NOT EXISTS chat_reports (
        id                bigserial PRIMARY KEY,
        message_id        uuid         NOT NULL,
        room_key          varchar(255) NOT NULL,
        reporter_nickname varchar(255) NOT NULL,
        accused_nickname  varchar(255) NOT NULL,
        reason            varchar(255),
        case_id           bigint,
        created_at        timestamp(6),
        updated_at        timestamp(6)
    );

    CREATE INDEX IF NOT EXISTS idx_chat_reports_message ON chat_reports (message_id);

    -- One report per person per message. Ten clicks on the same line are one
    -- person's opinion, not ten pieces of evidence.
    CREATE UNIQUE INDEX IF NOT EXISTS uq_chat_reports_message_reporter
        ON chat_reports (message_id, reporter_nickname);
END $$;
