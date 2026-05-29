DO $$
BEGIN
    IF to_regclass('public.games') IS NOT NULL THEN
        ALTER TABLE games ADD COLUMN IF NOT EXISTS evaluation_cp INTEGER;
        ALTER TABLE games ADD COLUMN IF NOT EXISTS evaluation_mate INTEGER;
        ALTER TABLE games ADD COLUMN IF NOT EXISTS evaluation_depth INTEGER;
        ALTER TABLE games ADD COLUMN IF NOT EXISTS evaluation_best_move VARCHAR(255);
        ALTER TABLE games ADD COLUMN IF NOT EXISTS evaluation_engine VARCHAR(255);
    END IF;
END $$;

DO $$
BEGIN
    IF to_regclass('public.game_rounds') IS NOT NULL THEN
        ALTER TABLE game_rounds ADD COLUMN IF NOT EXISTS evaluation_cp INTEGER;
        ALTER TABLE game_rounds ADD COLUMN IF NOT EXISTS evaluation_mate INTEGER;
        ALTER TABLE game_rounds ADD COLUMN IF NOT EXISTS evaluation_depth INTEGER;
        ALTER TABLE game_rounds ADD COLUMN IF NOT EXISTS evaluation_best_move VARCHAR(255);
        ALTER TABLE game_rounds ADD COLUMN IF NOT EXISTS evaluation_engine VARCHAR(255);
    END IF;
END $$;

DO $$
BEGIN
    IF to_regclass('public.moves') IS NOT NULL THEN
        ALTER TABLE moves ADD COLUMN IF NOT EXISTS evaluation_cp INTEGER;
        ALTER TABLE moves ADD COLUMN IF NOT EXISTS evaluation_mate INTEGER;
        ALTER TABLE moves ADD COLUMN IF NOT EXISTS evaluation_depth INTEGER;
        ALTER TABLE moves ADD COLUMN IF NOT EXISTS evaluation_best_move VARCHAR(255);
        ALTER TABLE moves ADD COLUMN IF NOT EXISTS evaluation_engine VARCHAR(255);
    END IF;
END $$;

CREATE TABLE IF NOT EXISTS position_evaluations (
    id BIGSERIAL PRIMARY KEY,
    game_id VARCHAR(255) NOT NULL,
    round_number INTEGER NOT NULL,
    move_number INTEGER,
    fen TEXT NOT NULL,
    variant VARCHAR(255) NOT NULL,
    engine VARCHAR(255) NOT NULL,
    engine_version VARCHAR(255),
    depth INTEGER,
    movetime_ms INTEGER NOT NULL,
    cp INTEGER,
    mate INTEGER,
    best_move VARCHAR(255),
    created_at TIMESTAMP,
    updated_at TIMESTAMP
);

CREATE INDEX IF NOT EXISTS idx_position_evaluations_game_round_move
    ON position_evaluations(game_id, round_number, move_number);
