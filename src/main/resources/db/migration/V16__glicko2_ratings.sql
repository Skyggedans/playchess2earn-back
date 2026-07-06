-- Glicko-2 per-(variant, speed) ratings + per-game history. Also created by
-- Hibernate (ddl-auto=update); guarded + idempotent. No enum CHECK constraints:
-- variant/speed are written exclusively from Kotlin enums, and Hibernate does
-- not add CHECKs to columns that already exist, so we avoid the per-enum-value
-- migration burden documented for notifications.type.
CREATE TABLE IF NOT EXISTS user_ratings (
    id             BIGSERIAL PRIMARY KEY,
    user_id        BIGINT NOT NULL REFERENCES users(id),
    variant        VARCHAR(255) NOT NULL,
    speed          VARCHAR(255) NOT NULL,
    rating         DOUBLE PRECISION NOT NULL DEFAULT 1500,
    rd             DOUBLE PRECISION NOT NULL DEFAULT 350,
    volatility     DOUBLE PRECISION NOT NULL DEFAULT 0.06,
    games_count    INTEGER NOT NULL DEFAULT 0,
    peak           DOUBLE PRECISION NOT NULL DEFAULT 1500,
    lowest         DOUBLE PRECISION NOT NULL DEFAULT 1500,
    last_played_at TIMESTAMP WITH TIME ZONE,
    created_at     TIMESTAMP,
    updated_at     TIMESTAMP,
    CONSTRAINT uq_user_ratings UNIQUE (user_id, variant, speed)
);

CREATE INDEX IF NOT EXISTS idx_user_ratings_user ON user_ratings(user_id);

CREATE TABLE IF NOT EXISTS rating_history (
    id          BIGSERIAL PRIMARY KEY,
    user_id     BIGINT NOT NULL REFERENCES users(id),
    variant     VARCHAR(255) NOT NULL,
    speed       VARCHAR(255) NOT NULL,
    rating      DOUBLE PRECISION NOT NULL,
    rd          DOUBLE PRECISION NOT NULL,
    volatility  DOUBLE PRECISION NOT NULL,
    game_id     VARCHAR(255) NOT NULL,
    created_at  TIMESTAMP,
    updated_at  TIMESTAMP
);

CREATE INDEX IF NOT EXISTS idx_rating_history_user_cat
    ON rating_history(user_id, variant, speed, created_at);
