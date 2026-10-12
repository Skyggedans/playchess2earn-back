-- Sign-in values the account-link graph treats as infrastructure (EG-543).
--
-- The session sources (SESSION_IP, SESSION_IP_UA) had no degree cap, so N
-- accounts behind one NAT -- an office, a campus, a carrier's CGNAT -- made
-- N(N-1)/2 account_links rows per source on every scan; on the EG-503 stand
-- 1194 accounts on the gateway's address kept the scan running for 937 s and
-- more. A value shared by more accounts than its cap now gets no pairs at all,
-- and one row here instead: the session sources' counterpart of
-- collusion_addresses, so "why were these two not linked?" still has an answer
-- on disk.
--
-- Written only by a native upsert that names no id, hence BIGSERIAL (the entity
-- is IDENTITY). detail_value is TEXT because a fingerprint is `ip|user-agent`,
-- up to 1070 characters (EG-500); `source` gets no CHECK, as in V59, because
-- ddl-auto never widens one. Like account_links.detail_value, it is PII: only
-- the scan reads it.
CREATE TABLE IF NOT EXISTS account_link_infrastructure (
    id            BIGSERIAL PRIMARY KEY,
    source        VARCHAR(255) NOT NULL,
    detail_value  TEXT         NOT NULL,
    degree        INTEGER      NOT NULL DEFAULT 0,
    first_seen_at TIMESTAMP,
    last_seen_at  TIMESTAMP,
    created_at    TIMESTAMP,
    updated_at    TIMESTAMP,
    CONSTRAINT uq_account_link_infrastructure UNIQUE (source, detail_value)
);
