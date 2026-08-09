-- Two things the disconnect-forfeit feature needs in the schema.
--
-- 1) GameStatus gains FORFEIT: a player whose realtime session stayed down past
--    the disconnect grace window loses the game. Hibernate emits a CHECK per
--    @Enumerated(STRING) column but never widens an existing one
--    (ddl-auto=update only adds), so without this every forfeit write fails with
--    a check-constraint violation — the V8 situation, same fix.
--
-- 2) The result popup shows an exact payout breakdown. MoneyService computes the
--    rake at settlement and discards it, so the numbers have nowhere to come
--    from afterwards; persist what was settled on the game row instead of
--    recomputing it later against a rake that may have changed since.
--    Nullable throughout: casual games (no stake) never settle money.
--
-- Both tables are guarded because on a fresh database Hibernate creates them
-- after Flyway runs, with the up-to-date constraint already in place.
DO $$
BEGIN
    IF to_regclass('public.games') IS NOT NULL THEN
        ALTER TABLE games DROP CONSTRAINT IF EXISTS games_status_check;

        ALTER TABLE games ADD CONSTRAINT games_status_check CHECK (status IN (
            'WAITING_FOR_OPPONENT', 'START', 'PROGRESS', 'FINISH', 'TIMEOUT',
            'OFFER_DRAW', 'DRAW', 'RESIGN', 'OFFER_REVERT_MOVE', 'REVERT_MOVE',
            'OFFER_REMATCH', 'CANCEL', 'FORFEIT'
        ));

        ALTER TABLE games ADD COLUMN IF NOT EXISTS stake_amount NUMERIC(19, 2);
        ALTER TABLE games ADD COLUMN IF NOT EXISTS rake_amount NUMERIC(19, 2);
        ALTER TABLE games ADD COLUMN IF NOT EXISTS settled BOOLEAN;
    END IF;

    IF to_regclass('public.game_rounds') IS NOT NULL THEN
        ALTER TABLE game_rounds DROP CONSTRAINT IF EXISTS game_rounds_status_check;

        ALTER TABLE game_rounds ADD CONSTRAINT game_rounds_status_check CHECK (status IN (
            'WAITING_FOR_OPPONENT', 'START', 'PROGRESS', 'FINISH', 'TIMEOUT',
            'OFFER_DRAW', 'DRAW', 'RESIGN', 'OFFER_REVERT_MOVE', 'REVERT_MOVE',
            'OFFER_REMATCH', 'CANCEL', 'FORFEIT'
        ));
    END IF;
END $$;
