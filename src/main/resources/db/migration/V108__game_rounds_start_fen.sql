-- The position a round started from.
--
-- Nothing recorded it: `games.fen` is seeded from a fresh board and overwritten
-- by the first move, and `game_rounds.fen` mirrors it. For CLASSIC that is
-- harmless — the start position is the standard array — but a CHESS_960 round
-- begins from a shuffled back rank that cannot be reproduced from the moves,
-- so every 960 game ever played here is unexportable and un-replayable.
--
-- This fixes nothing retroactively. It stops the set growing.
ALTER TABLE IF EXISTS game_rounds
    ADD COLUMN IF NOT EXISTS start_fen VARCHAR(255);
