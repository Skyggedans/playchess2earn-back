-- Games gain a conclusion reason: how the game ended, as a rule rather than as
-- a status.
--
-- `status` cannot answer it. DRAW covers an agreement, a stalemate, the
-- fifty-move rule and a dead position; FINISH covers only checkmate. The result
-- screen has to name the cause out loud ("Draw by agreement", "You resigned"),
-- and until now the client guessed it by re-deriving mate and stalemate from the
-- FEN — which cannot distinguish an agreed draw from a stalemate at all, because
-- `offer_nickname` is nulled in place by the accept.
--
-- Hibernate emits a CHECK per @Enumerated(STRING) column when it creates the
-- table and never widens an existing one (ddl-auto=update only adds), so the
-- constraint is written here explicitly — the V51 situation, same fix. `games`
-- and `game_rounds` carry the same shape and are widened together, as they have
-- been since V8.
--
-- Both tables are guarded because on a fresh database Hibernate creates them
-- after Flyway runs, with the up-to-date constraint already in place.
DO $$
BEGIN
    IF to_regclass('public.games') IS NOT NULL THEN
        ALTER TABLE games ADD COLUMN IF NOT EXISTS conclusion_reason VARCHAR(255);

        ALTER TABLE games DROP CONSTRAINT IF EXISTS games_conclusion_reason_check;

        ALTER TABLE games ADD CONSTRAINT games_conclusion_reason_check CHECK (
            conclusion_reason IS NULL OR conclusion_reason IN (
                'CHECKMATE', 'RESIGNATION', 'TIMEOUT', 'DISCONNECT', 'AGREEMENT',
                'STALEMATE', 'FIFTY_MOVE', 'INSUFFICIENT_MATERIAL', 'ABORTED'
            )
        );
    END IF;

    IF to_regclass('public.game_rounds') IS NOT NULL THEN
        ALTER TABLE game_rounds ADD COLUMN IF NOT EXISTS conclusion_reason VARCHAR(255);

        ALTER TABLE game_rounds DROP CONSTRAINT IF EXISTS game_rounds_conclusion_reason_check;

        ALTER TABLE game_rounds ADD CONSTRAINT game_rounds_conclusion_reason_check CHECK (
            conclusion_reason IS NULL OR conclusion_reason IN (
                'CHECKMATE', 'RESIGNATION', 'TIMEOUT', 'DISCONNECT', 'AGREEMENT',
                'STALEMATE', 'FIFTY_MOVE', 'INSUFFICIENT_MATERIAL', 'ABORTED'
            )
        );
    END IF;
END $$;
