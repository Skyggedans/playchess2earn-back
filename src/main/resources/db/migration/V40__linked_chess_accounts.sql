-- Verified links to external chess sites (lichess.org / chess.com), created during
-- onboarding. A row is PENDING while ownership is being proven — lichess via
-- OAuth2 + PKCE, chess.com via a one-time profile-code challenge held in
-- challenge_token — and VERIFIED once proven, at which point the per-speed rating
-- snapshot (rating_* / games_*) is frozen for the profile badge and the one-time
-- rating seed. One row per (user, platform); a VERIFIED external identity maps to
-- at most one app account (partial unique index).
--
-- Also created by Hibernate (ddl-auto=update); guarded + idempotent. The enum
-- CHECKs match the small stable enums Hibernate generates for the columns, so a
-- Flyway- vs Hibernate-created table does not drift.
CREATE TABLE IF NOT EXISTS linked_chess_accounts (
    id                  BIGSERIAL PRIMARY KEY,
    user_id             BIGINT       NOT NULL REFERENCES users(id),
    platform            VARCHAR(255) NOT NULL CHECK (platform IN ('LICHESS', 'CHESSDOTCOM')),
    external_username   VARCHAR(255) NOT NULL,
    status              VARCHAR(255) NOT NULL CHECK (status IN ('PENDING', 'VERIFIED')),
    verified_at         TIMESTAMP,
    rating_bullet       INTEGER,
    rating_blitz        INTEGER,
    rating_rapid        INTEGER,
    rating_classical    INTEGER,
    games_bullet        INTEGER,
    games_blitz         INTEGER,
    games_rapid         INTEGER,
    games_classical     INTEGER,
    challenge_token     VARCHAR(255),
    challenge_issued_at TIMESTAMP,
    created_at          TIMESTAMP,
    updated_at          TIMESTAMP,
    CONSTRAINT uq_linked_user_platform UNIQUE (user_id, platform)
);

-- One external identity -> at most one app account, among verified links only.
CREATE UNIQUE INDEX IF NOT EXISTS uq_linked_verified_identity
    ON linked_chess_accounts (platform, lower(external_username))
    WHERE status = 'VERIFIED';

CREATE INDEX IF NOT EXISTS idx_linked_user ON linked_chess_accounts(user_id);
