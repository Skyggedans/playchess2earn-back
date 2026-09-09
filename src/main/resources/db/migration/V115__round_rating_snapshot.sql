-- Per-round rating numbers, so a head-to-head list can show what each game
-- actually cost or paid.
--
-- Until now the only rating figures on a played board were Game.whiteRatingDelta
-- / blackRatingDelta -- and those are ACCUMULATED across every round of a match
-- (GameService.settleRating), so a match of four boards carries one summed
-- number and no per-board detail. The head-to-head panel lists boards, one row
-- each, with the delta that board produced and the rating it left the player on.
-- Neither is recoverable after the fact: Glicko-2 is path-dependent, and a
-- suffix-sum over the deltas of two players' shared games would have to cover
-- every OTHER game each played in between to land on the right number.
--
-- So they are captured at settlement instead, on the round they belong to.
-- Nullable throughout, and no backfill: a round played before this migration
-- has no honest value to put here, and the panel renders those cells as "--"
-- rather than inventing one. Casual rounds stay null forever -- nothing was
-- rated.
--
-- Guarded like V51: on a fresh database Hibernate creates game_rounds after
-- Flyway has run, already carrying these columns.
DO $$
BEGIN
    IF to_regclass('public.game_rounds') IS NOT NULL THEN
        ALTER TABLE game_rounds ADD COLUMN IF NOT EXISTS white_rating_delta INTEGER;
        ALTER TABLE game_rounds ADD COLUMN IF NOT EXISTS black_rating_delta INTEGER;
        ALTER TABLE game_rounds ADD COLUMN IF NOT EXISTS white_rating_after INTEGER;
        ALTER TABLE game_rounds ADD COLUMN IF NOT EXISTS black_rating_after INTEGER;
    END IF;
END $$;
