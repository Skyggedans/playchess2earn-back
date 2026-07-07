-- Switch piece_set / board_theme from CHECK-constrained placeholder enums to
-- free-form chessground keys (the client exposes a curated subset of ~40 piece
-- sets / ~30 board themes and is the source of truth). Drop the CHECK
-- constraints, remap legacy values to real chessground keys, and reset defaults.
ALTER TABLE user_settings DROP CONSTRAINT IF EXISTS user_settings_piece_set_check;
ALTER TABLE user_settings DROP CONSTRAINT IF EXISTS user_settings_board_theme_check;

-- Legacy piece sets had no real counterpart -> fall back to the default set.
UPDATE user_settings
    SET piece_set = 'cburnett'
    WHERE piece_set NOT IN (
        'cburnett', 'merida', 'alpha', 'staunty',
        'horsey', 'gioco', 'maestro', 'pixel'
    );

-- Legacy board themes map onto the closest chessground scheme.
UPDATE user_settings SET board_theme = CASE board_theme
    WHEN 'CLASSIC'  THEN 'brown'
    WHEN 'WALNUT'   THEN 'wood'
    WHEN 'EMERALD'  THEN 'green'
    WHEN 'MIDNIGHT' THEN 'blue'
    ELSE board_theme
END;

UPDATE user_settings
    SET board_theme = 'brown'
    WHERE board_theme NOT IN (
        'brown', 'blue', 'green', 'wood',
        'marble', 'maple', 'purple', 'ic'
    );

ALTER TABLE user_settings ALTER COLUMN piece_set SET DEFAULT 'cburnett';
ALTER TABLE user_settings ALTER COLUMN board_theme SET DEFAULT 'brown';
