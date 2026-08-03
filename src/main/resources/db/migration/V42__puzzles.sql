-- The puzzle bank: tactics positions imported from the Lichess open database
-- (CC0 1.0). Content only — sessions and ratings land in V43/V44.
--
-- fen is stored ALREADY ADVANCED past the puzzle's setup move. In the Lichess
-- CSV the FEN column is the position before the opponent plays Moves[0], and
-- only what follows is the solver's problem; storing the raw column would show
-- the wrong side to move. setup_uci keeps that move for provenance.
--
-- solution_uci is the whole line, space-separated, with even indices the
-- solver's moves and odd indices the opponent's scripted replies. It is read
-- exclusively inside PuzzleValidator and never reaches a DTO — that is the whole
-- anti-cheat story for a money feature.
--
-- sort_key is a stable random in [0, 1) assigned at import so selection can seek
-- into (rating, sort_key) from a random point instead of sorting a 300k-row
-- rating band by random() on every request.
--
-- Also created by Hibernate (ddl-auto=update); guarded + idempotent, and column
-- types match what Hibernate would generate so a Flyway- vs Hibernate-created
-- table does not drift.

CREATE TABLE IF NOT EXISTS puzzles (
    id           BIGSERIAL        PRIMARY KEY,
    lichess_id   VARCHAR(16)      NOT NULL,
    fen          VARCHAR(120)     NOT NULL,
    setup_uci    VARCHAR(6),
    solution_uci VARCHAR(255)     NOT NULL,
    ply_count    INTEGER          NOT NULL,
    rating       INTEGER          NOT NULL,
    rating_dev   INTEGER          NOT NULL,
    popularity   INTEGER          NOT NULL DEFAULT 0,
    nb_plays     INTEGER          NOT NULL DEFAULT 0,
    themes       VARCHAR(512)     NOT NULL DEFAULT '',
    opening_tags VARCHAR(255),
    game_url     VARCHAR(255),
    sort_key     DOUBLE PRECISION NOT NULL,
    enabled      BOOLEAN          NOT NULL DEFAULT TRUE,
    created_at   TIMESTAMP,
    updated_at   TIMESTAMP,
    CONSTRAINT uq_puzzles_lichess_id UNIQUE (lichess_id)
);

-- The selection path: a partial index so the disabled tail costs nothing.
CREATE INDEX IF NOT EXISTS idx_puzzles_pick ON puzzles(rating, sort_key) WHERE enabled;
