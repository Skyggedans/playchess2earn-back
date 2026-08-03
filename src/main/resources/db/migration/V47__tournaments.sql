-- Arena tournaments: the event, its registered players, and the games the
-- pairer creates between them.
--
-- There is no round structure. A tournament is a window of wall-clock time
-- (starts_at .. ends_at); players who finish a game go straight back into the
-- pool and are paired again against whoever is nearest them in the standings.
-- That is what makes late join possible and why `tournament_pairings` carries a
-- monotonic `sequence` rather than a round number.
--
-- Every term that decides money or eligibility is stored on the row rather than
-- read from configuration at settlement time (entry_fee, rake_bps, prize_fund,
-- prize_fund_split, prize_split_bps, sponsor_amount, pot). A configuration
-- change must never retroactively alter what a running tournament pays — the
-- same rule V43 states for puzzle sessions.
--
-- `speed`, `duration_mins` and `source` are denormalised so every lobby filter
-- is an index lookup instead of a computed predicate over the whole schedule.
--
-- The enum columns deliberately carry NO CHECK constraint, following V16, V31
-- and V43: these enums are expected to grow, are written exclusively from
-- Kotlin, and notifications.type needed six migrations purely to widen its CHECK.
-- balance_transactions.type remains the sole counter-example.
--
-- Also created by Hibernate (ddl-auto=update); guarded + idempotent.

CREATE TABLE IF NOT EXISTS tournaments (
    id                 VARCHAR(16)    PRIMARY KEY,
    name               VARCHAR(255)   NOT NULL,
    slug               VARCHAR(32)    NOT NULL UNIQUE,
    visibility         VARCHAR(255)   NOT NULL DEFAULT 'PUBLIC',
    invite_token       VARCHAR(32),
    status             VARCHAR(255)   NOT NULL DEFAULT 'SCHEDULED',
    source             VARCHAR(255)   NOT NULL DEFAULT 'COMMUNITY',
    organizer_id       BIGINT         NOT NULL REFERENCES users(id),
    club_only          BOOLEAN        NOT NULL DEFAULT FALSE,
    variant            VARCHAR(255)   NOT NULL DEFAULT 'CLASSIC',
    speed              VARCHAR(255)   NOT NULL DEFAULT 'BLITZ',
    time_limit         VARCHAR(255)   NOT NULL DEFAULT 'LIMITED',
    time_base_ms       INTEGER        NOT NULL DEFAULT 180000,
    time_increment_ms  INTEGER        NOT NULL DEFAULT 0,
    starts_at          TIMESTAMP      NOT NULL,
    ends_at            TIMESTAMP      NOT NULL,
    duration_mins      INTEGER        NOT NULL,
    max_players        INTEGER        NOT NULL DEFAULT 100,
    min_players        INTEGER        NOT NULL DEFAULT 2,
    late_join_until    TIMESTAMP,
    min_games_played   INTEGER        NOT NULL DEFAULT 0,
    min_reputation     INTEGER        NOT NULL DEFAULT 0,
    rating_min         INTEGER,
    rating_max         INTEGER,
    allow_voice        BOOLEAN        NOT NULL DEFAULT TRUE,
    recording_mode     VARCHAR(255)   NOT NULL DEFAULT 'OFF',
    rated              BOOLEAN        NOT NULL DEFAULT TRUE,
    prize_model        VARCHAR(255)   NOT NULL DEFAULT 'FREE',
    entry_fee          NUMERIC(19, 2) NOT NULL DEFAULT 0,
    rake_bps           INTEGER        NOT NULL DEFAULT 0,
    prize_fund         NUMERIC(19, 2) NOT NULL DEFAULT 0,
    prize_fund_split   VARCHAR(512),
    prize_split_bps    VARCHAR(255)   NOT NULL DEFAULT '5000,3000,2000',
    sponsor_name       VARCHAR(255),
    sponsor_logo_url   VARCHAR(255),
    sponsor_accent     VARCHAR(16),
    sponsor_amount     NUMERIC(19, 2) NOT NULL DEFAULT 0,
    sponsor_split      VARCHAR(512),
    started_at         TIMESTAMP,
    finished_at        TIMESTAMP,
    settled_at         TIMESTAMP,
    canceled_at        TIMESTAMP,
    pot                NUMERIC(19, 2) NOT NULL DEFAULT 0,
    created_at         TIMESTAMP,
    updated_at         TIMESTAMP
);

-- The lobby's window predicate is an overlap (starts_at < :to AND ends_at >
-- :from), so a tournament that started yesterday and is still running shows up
-- in today's list. Both columns are in the index for that reason.
CREATE INDEX IF NOT EXISTS idx_tournaments_window ON tournaments(starts_at, ends_at);
CREATE INDEX IF NOT EXISTS idx_tournaments_status_starts ON tournaments(status, starts_at);
CREATE INDEX IF NOT EXISTS idx_tournaments_speed_starts ON tournaments(speed, starts_at);
CREATE INDEX IF NOT EXISTS idx_tournaments_variant_starts ON tournaments(variant, starts_at);
CREATE INDEX IF NOT EXISTS idx_tournaments_organizer ON tournaments(organizer_id, created_at);

-- Backs the lobby's "Partner tournaments" group. Partial because sponsored
-- events are a small minority of the schedule.
CREATE INDEX IF NOT EXISTS idx_tournaments_sponsored
    ON tournaments(starts_at) WHERE sponsor_name IS NOT NULL;

CREATE TABLE IF NOT EXISTS tournament_players (
    id                  BIGSERIAL      PRIMARY KEY,
    tournament_id       VARCHAR(16)    NOT NULL REFERENCES tournaments(id),
    user_id             BIGINT         NOT NULL REFERENCES users(id),
    status              VARCHAR(255)   NOT NULL DEFAULT 'REGISTERED',
    seed_rating         INTEGER        NOT NULL DEFAULT 1500,
    points              INTEGER        NOT NULL DEFAULT 0,
    games_played        INTEGER        NOT NULL DEFAULT 0,
    wins                INTEGER        NOT NULL DEFAULT 0,
    draws               INTEGER        NOT NULL DEFAULT 0,
    losses              INTEGER        NOT NULL DEFAULT 0,
    streak_wins         INTEGER        NOT NULL DEFAULT 0,
    on_fire             BOOLEAN        NOT NULL DEFAULT FALSE,
    white_count         INTEGER        NOT NULL DEFAULT 0,
    opponent_rating_sum BIGINT         NOT NULL DEFAULT 0,
    performance_sum     BIGINT         NOT NULL DEFAULT 0,
    place               INTEGER,
    prize               NUMERIC(19, 2) NOT NULL DEFAULT 0,
    entry_paid          NUMERIC(19, 2) NOT NULL DEFAULT 0,
    joined_at           TIMESTAMP      NOT NULL,
    left_at             TIMESTAMP,
    paid_at             TIMESTAMP,
    created_at          TIMESTAMP,
    updated_at          TIMESTAMP,
    CONSTRAINT uq_tournament_players UNIQUE (tournament_id, user_id)
);

-- The standings order, and the only ordering settlement may use: points, then
-- the "tournament performance" tie-break. Also the pairing tick's read.
CREATE INDEX IF NOT EXISTS idx_tournament_players_rank
    ON tournament_players(tournament_id, points DESC, performance_sum DESC);

-- Backs the lobby's "I joined" filter and the calendar's joined-day markers.
CREATE INDEX IF NOT EXISTS idx_tournament_players_user ON tournament_players(user_id);

-- One game the arena created. game_id is the real Game's id (which it shares
-- with its LobbyGame via @MapsId) and deliberately carries NO foreign key: the
-- `game` module must not gain a dependency on `tournament`. The UNIQUE on it is
-- the last line of defence against two nodes recording the same pairing twice.
CREATE TABLE IF NOT EXISTS tournament_pairings (
    id             BIGSERIAL    PRIMARY KEY,
    tournament_id  VARCHAR(16)  NOT NULL REFERENCES tournaments(id),
    game_id        VARCHAR(16)  NOT NULL UNIQUE,
    sequence       INTEGER      NOT NULL,
    board_number   INTEGER      NOT NULL,
    white_user_id  BIGINT       NOT NULL REFERENCES users(id),
    black_user_id  BIGINT       NOT NULL REFERENCES users(id),
    white_points   INTEGER      NOT NULL DEFAULT 0,
    black_points   INTEGER      NOT NULL DEFAULT 0,
    white_on_fire  BOOLEAN      NOT NULL DEFAULT FALSE,
    black_on_fire  BOOLEAN      NOT NULL DEFAULT FALSE,
    winner_user_id BIGINT,
    result         VARCHAR(255),
    started_at     TIMESTAMP    NOT NULL,
    finished_at    TIMESTAMP,
    created_at     TIMESTAMP,
    updated_at     TIMESTAMP
);

-- Boards in play: the live board list, the board-number allocator, and the
-- "is anything still running" check the finishing state waits on.
CREATE INDEX IF NOT EXISTS idx_tournament_pairings_live
    ON tournament_pairings(tournament_id, finished_at);

-- One player's games in play order — the standings score chips and the
-- rematch-avoidance history.
CREATE INDEX IF NOT EXISTS idx_tournament_pairings_white
    ON tournament_pairings(tournament_id, white_user_id, sequence);
CREATE INDEX IF NOT EXISTS idx_tournament_pairings_black
    ON tournament_pairings(tournament_id, black_user_id, sequence);
