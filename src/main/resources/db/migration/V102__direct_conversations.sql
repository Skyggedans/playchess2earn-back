-- Direct messages: the inbox side.
--
-- WHY THERE IS NO direct_messages TABLE
--
-- The messages are ordinary `chat_messages` rows of type PRIVATE, in a room
-- keyed `dm:{low}:{high}`. That value already exists in ChatMessageType and V62
-- already admits it, so this needs no CHECK widening at all — which is the
-- strongest practical argument against inventing a DIRECT value beside it.
--
-- Everything a room already has comes with it: normalisation and bidi
-- stripping, the mute a Tribunal imposed, flood control counted per user across
-- ALL rooms (so a DM is not a new surface to evade a limit on), reporting into
-- the CHAT_ABUSE pipeline, hide-on-verdict and restore-on-appeal, the retention
-- sweep, and reply/quote.
--
-- WHAT A ROOM DOES NOT HAVE is an inbox: a per-pair aggregate with unread
-- counts, a preview and a stable ordering. That is this table, and only this
-- table.
--
-- WHY AN ORDERED PAIR
--
-- A conversation is symmetric, so there is no requester and no addressee. The
-- unique index over (low, high) is the only level at which two people opening
-- the same thread at the same moment cannot both succeed.
--
-- WHY HIGH-WATER MARKS RATHER THAN chat_messages.read
--
-- Marking a thread read is then ONE write instead of N, and the unread count
-- survives the retention sweep deleting the very rows it counted.
-- `chat_messages.read` stays what it has always been: unused.
--
-- Guarded and idempotent; Hibernate creates the same table afterwards and finds
-- it already there.

CREATE TABLE IF NOT EXISTS direct_conversations (
    id                   BIGSERIAL PRIMARY KEY,
    low_user_id          BIGINT    NOT NULL REFERENCES users(id),
    high_user_id         BIGINT    NOT NULL REFERENCES users(id),
    room_key             VARCHAR(64) NOT NULL,
    last_message_at      TIMESTAMP,
    last_message_preview TEXT,
    low_last_read_at     TIMESTAMP,
    high_last_read_at    TIMESTAMP,
    created_at           TIMESTAMP,
    updated_at           TIMESTAMP,

    CONSTRAINT uq_direct_conversations_pair UNIQUE (low_user_id, high_user_id),
    -- The pair is ordered, and a conversation with yourself is not a thing.
    CONSTRAINT ck_direct_conversations_order CHECK (low_user_id < high_user_id)
);

-- The inbox reads one side at a time, most recent first.
CREATE INDEX IF NOT EXISTS idx_direct_conversations_low
    ON direct_conversations (low_user_id, last_message_at);
CREATE INDEX IF NOT EXISTS idx_direct_conversations_high
    ON direct_conversations (high_user_id, last_message_at);

-- The thread page and the unread count both read one room ordered by time.
--
-- Guarded: chat_messages belongs to Hibernate, so on a database created from
-- scratch it does not exist yet when Flyway runs — V62's argument, verbatim.
DO $$
BEGIN
    IF to_regclass('public.chat_messages') IS NULL THEN
        RETURN;
    END IF;

    CREATE INDEX IF NOT EXISTS idx_chat_messages_room_created
        ON chat_messages (lobby_game_id, created_at) WHERE hidden = false;
END $$;
