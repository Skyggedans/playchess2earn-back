-- Client telemetry on a puzzle attempt (EG-821).
--
-- A paid puzzle move may now carry what the solve screen saw since the
-- position was served: focus losses, hidden time, pointer activity, whether
-- the pointer hovered before the move, the input kind, the webdriver flag and
-- the platform. Summed over the attempt's moves and kept as fair-play
-- evidence for the puzzle risk score (EG-818), never scored on its own.
--
-- All nullable: null is a move from a client that sends none, which is not
-- the same thing as a clean one. No keystrokes, no screen content, nothing a
-- player typed or looked at — counts and flags.
DO $$
BEGIN
    IF to_regclass('public.puzzle_attempts') IS NULL THEN
        RETURN;
    END IF;

    ALTER TABLE puzzle_attempts ADD COLUMN IF NOT EXISTS telemetry_moves INTEGER;
    ALTER TABLE puzzle_attempts ADD COLUMN IF NOT EXISTS telemetry_blur_count INTEGER;
    ALTER TABLE puzzle_attempts ADD COLUMN IF NOT EXISTS telemetry_hidden_ms BIGINT;
    ALTER TABLE puzzle_attempts ADD COLUMN IF NOT EXISTS telemetry_pointer_events INTEGER;
    ALTER TABLE puzzle_attempts ADD COLUMN IF NOT EXISTS telemetry_unhovered_moves INTEGER;
    ALTER TABLE puzzle_attempts ADD COLUMN IF NOT EXISTS telemetry_input_kind VARCHAR(16);
    ALTER TABLE puzzle_attempts ADD COLUMN IF NOT EXISTS telemetry_webdriver BOOLEAN;
    ALTER TABLE puzzle_attempts ADD COLUMN IF NOT EXISTS telemetry_platform VARCHAR(16);
END $$;
