-- The table behind a "7-day chat mute", which TribunalCaseType.CHAT_ABUSE has
-- promised players since it shipped and nothing could carry out.
--
-- Deliberately its own table rather than a flag on account_locks: a lock stops
-- somebody entering games, a mute stops them talking. One column for both would
-- mean either muting every convicted cheat or barring every rude player from
-- the board, and neither is the sentence that was published.
--
-- ddl-auto would create the table but not the foreign key or the index, which
-- is why this is written out — same reason V53/V58/V59 exist. Guarded on users
-- because on a fresh database Flyway runs before Hibernate has created it.
DO $$
BEGIN
    IF to_regclass('public.users') IS NOT NULL THEN
        CREATE TABLE IF NOT EXISTS chat_mutes (
            id          bigserial PRIMARY KEY,
            user_id     bigint      NOT NULL REFERENCES users (id),
            reason      varchar(255) NOT NULL,
            case_id     bigint,
            muted_at    timestamp(6) NOT NULL,
            muted_until timestamp(6),
            lifted_at   timestamp(6),
            lift_reason varchar(255),
            created_at  timestamp(6),
            updated_at  timestamp(6)
        );

        -- Read on every post, in every room: the mute lookup is on the hot path.
        CREATE INDEX IF NOT EXISTS idx_chat_mutes_user ON chat_mutes (user_id);

        -- One mute per case. Re-resolving a case must not stack sentences; the
        -- service checks too, but a concurrent double verdict is exactly what a
        -- service-level check cannot see.
        CREATE UNIQUE INDEX IF NOT EXISTS uq_chat_mutes_case
            ON chat_mutes (case_id) WHERE case_id IS NOT NULL;
    END IF;
END $$;
