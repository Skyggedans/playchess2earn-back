-- A deadline for each side's first move of a round with a clock (EG-492).
--
-- The clock starts on black's first move, so until then nothing ran: a player
-- who stayed connected and never moved held both stakes for up to a day, and
-- the only way out was an abort that charged the player who had been waiting.
-- `first_move_deadline` is when the first move now due must be made by --
-- white's at the start of a round, black's once white has moved -- and NULL
-- once both have moved, on a board without a clock and on a finished one. The
-- sweep that voids a round past it reads the deadline from here; Redis only
-- indexes it. TIMESTAMP like `settled_at` (V95), the type Hibernate gives the
-- entity's java.util.Date.
--
-- A round voided that way ends with the new reason NO_FIRST_MOVE, so both
-- conclusion-reason CHECKs written by V116 are rewritten with it: Hibernate
-- never widens a CHECK it did not create (the V51 and V116 situation). The
-- column is re-declared IF NOT EXISTS so this block stands on its own.
--
-- Guarded like V116; on a fresh database the bootstrap callback has created
-- both tables by now.
DO $$
BEGIN
    IF to_regclass('public.games') IS NOT NULL THEN
        ALTER TABLE games ADD COLUMN IF NOT EXISTS first_move_deadline TIMESTAMP;
        ALTER TABLE games ADD COLUMN IF NOT EXISTS conclusion_reason VARCHAR(255);

        ALTER TABLE games DROP CONSTRAINT IF EXISTS games_conclusion_reason_check;

        ALTER TABLE games ADD CONSTRAINT games_conclusion_reason_check CHECK (
            conclusion_reason IS NULL OR conclusion_reason IN (
                'CHECKMATE', 'RESIGNATION', 'TIMEOUT', 'DISCONNECT', 'AGREEMENT',
                'STALEMATE', 'FIFTY_MOVE', 'INSUFFICIENT_MATERIAL', 'ABORTED',
                'NO_FIRST_MOVE'
            )
        );
    END IF;

    IF to_regclass('public.game_rounds') IS NOT NULL THEN
        ALTER TABLE game_rounds ADD COLUMN IF NOT EXISTS conclusion_reason VARCHAR(255);

        ALTER TABLE game_rounds DROP CONSTRAINT IF EXISTS game_rounds_conclusion_reason_check;

        ALTER TABLE game_rounds ADD CONSTRAINT game_rounds_conclusion_reason_check CHECK (
            conclusion_reason IS NULL OR conclusion_reason IN (
                'CHECKMATE', 'RESIGNATION', 'TIMEOUT', 'DISCONNECT', 'AGREEMENT',
                'STALEMATE', 'FIFTY_MOVE', 'INSUFFICIENT_MATERIAL', 'ABORTED',
                'NO_FIRST_MOVE'
            )
        );
    END IF;
END $$;
