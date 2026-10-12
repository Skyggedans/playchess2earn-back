-- A flag against a side that cannot mate is a draw (EG-533, FIDE 6.9): the
-- round ends DRAW with the new reason TIMEOUT_INSUFFICIENT_MATERIAL, so both
-- conclusion-reason CHECKs, last written by V125, are rewritten with it.
-- Hibernate never widens a CHECK it did not create (the V116 and V125
-- situation). The column is re-declared IF NOT EXISTS so this block stands
-- on its own.
--
-- Guarded like V125; on a fresh database the bootstrap callback has created
-- both tables by now.
DO $$
BEGIN
    IF to_regclass('public.games') IS NOT NULL THEN
        ALTER TABLE games ADD COLUMN IF NOT EXISTS conclusion_reason VARCHAR(255);

        ALTER TABLE games DROP CONSTRAINT IF EXISTS games_conclusion_reason_check;

        ALTER TABLE games ADD CONSTRAINT games_conclusion_reason_check CHECK (
            conclusion_reason IS NULL OR conclusion_reason IN (
                'CHECKMATE', 'RESIGNATION', 'TIMEOUT', 'DISCONNECT', 'AGREEMENT',
                'STALEMATE', 'FIFTY_MOVE', 'INSUFFICIENT_MATERIAL', 'ABORTED',
                'NO_FIRST_MOVE', 'TIMEOUT_INSUFFICIENT_MATERIAL'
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
                'NO_FIRST_MOVE', 'TIMEOUT_INSUFFICIENT_MATERIAL'
            )
        );
    END IF;
END $$;
