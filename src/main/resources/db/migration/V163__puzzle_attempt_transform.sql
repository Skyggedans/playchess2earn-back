-- The frame a puzzle attempt was served in (EG-817).
--
-- The bank is the public Lichess database, so a FEN -> solution table built
-- from it once answers every paid puzzle without an engine. A paid attempt is
-- now served mirrored a<->h, colour-flipped, or both, and the move, hint and
-- reply paths answer in that same frame for the attempt's whole life, so the
-- choice is kept on the row it was made for.
--
-- Every attempt served before this one was served as it is in the bank, which
-- is exactly what the default says. No CHECK: the value set is written only
-- from Kotlin, as puzzle_sessions.mode is (V43).
DO $$
BEGIN
    IF to_regclass('public.puzzle_attempts') IS NULL THEN
        RETURN;
    END IF;

    ALTER TABLE puzzle_attempts ADD COLUMN IF NOT EXISTS transform VARCHAR(16) NOT NULL DEFAULT 'IDENTITY';
END $$;
