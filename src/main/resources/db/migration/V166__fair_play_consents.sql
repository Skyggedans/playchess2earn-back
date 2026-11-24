-- Explicit, versioned, revocable fair-play consent (EG-825).
--
-- Paid modes open only behind a live PROCTORING grant of the version in force
-- (fairplay.consent.current-version, 1 today: move telemetry, statistical
-- analysis, payouts after review — no camera). ARENA is a separate, optional
-- consent. Free and rated play never ask for one.
--
-- A grant is a record, not a flag: revoking sets revoked_at, and granting
-- again writes a new row, so what a player agreed to, which version, when and
-- from which address and browser stays readable after they change their mind.
-- No FK on user_id, as on the other per-player ledgers.
CREATE TABLE IF NOT EXISTS fair_play_consents (
    id         bigserial    NOT NULL,
    user_id    bigint       NOT NULL,
    scope      varchar(16)  NOT NULL,
    version    integer      NOT NULL,
    granted_at timestamp(6) NOT NULL,
    revoked_at timestamp(6),
    ip         varchar(64),
    user_agent varchar(255),
    created_at timestamp(6),
    updated_at timestamp(6),
    CONSTRAINT fair_play_consents_pkey PRIMARY KEY (id),
    CONSTRAINT fair_play_consents_scope_check CHECK (scope IN ('PROCTORING', 'ARENA'))
);

CREATE INDEX IF NOT EXISTS idx_fair_play_consents_user_scope ON fair_play_consents (user_id, scope);
