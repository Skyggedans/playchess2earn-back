-- "Who wins?" — the crowd's call on a live tournament board (EG-870).
--
-- An opinion, worth nothing: no stake and no reward hang off a row. One per
-- account per board, enforced here so a double tap or two nodes cannot count a
-- voter twice, and written by an idempotent insert that never raises.
--
-- No FKs, as on tournament_visits: game_id is the pairing's game, which the
-- tournament tables already hold without a key, and a vote must never be the
-- reason a tournament, a game or an account cannot be deleted.
CREATE TABLE IF NOT EXISTS tournament_board_votes (
    id            BIGSERIAL PRIMARY KEY,
    tournament_id VARCHAR(64) NOT NULL,
    game_id       VARCHAR(16) NOT NULL,
    user_id       BIGINT      NOT NULL,
    pick          VARCHAR(8)  NOT NULL CHECK (pick IN ('WHITE', 'DRAW', 'BLACK')),
    created_at    TIMESTAMP,
    updated_at    TIMESTAMP,
    CONSTRAINT uq_tournament_board_votes UNIQUE (game_id, user_id)
);
