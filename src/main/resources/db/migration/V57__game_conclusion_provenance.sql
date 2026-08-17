-- Who ended the game by choosing to.
--
-- A resignation already names its author implicitly (`winner_side` negated), but
-- an agreed draw named nobody at all: `GameService.processOffer` sets
-- `offer_nickname` on the offer and nulls it **in place** on the accept, with no
-- audit row and no system chat message. A DRAW row was therefore
-- indistinguishable from a stalemate, a threefold repetition or the fifty-move
-- rule, and the player who proposed it was unrecoverable.
--
-- That matters for fair play: "one side was winning by a piece and a draw was
-- agreed" is a lead worth having, and it is worthless without knowing who asked.
--
-- Null for every ending the rules produced on their own, which is exactly the
-- distinction being recorded.
DO $$
BEGIN
    IF to_regclass('public.games') IS NOT NULL THEN
        ALTER TABLE games ADD COLUMN IF NOT EXISTS concluded_by VARCHAR(255);
    END IF;

    IF to_regclass('public.game_rounds') IS NOT NULL THEN
        ALTER TABLE game_rounds ADD COLUMN IF NOT EXISTS concluded_by VARCHAR(255);
    END IF;
END $$;
