-- What each round settled for, kept on the round itself.
--
-- Until now a round's settlement lived only on `games` (stake_amount,
-- rake_amount, settled, settled_at), and the rematch that opens the next round
-- clears those columns there -- the new round's result card must not show money
-- it has not played for. A staked series therefore kept only its current
-- round's record, and a fair-play verdict delivered while round 2 was being
-- played found nothing to refund (EG-434). game_rounds now keeps each round's
-- own copy, written when the round settles (GameService.syncCurrentRound) and
-- never cleared.
--
-- Backfilled for the one round the `games` row can still vouch for: the current
-- round of every game that carries a settlement. Earlier rounds of a series stay
-- null -- the database no longer holds what they settled for, and inventing it
-- would be worse than the gap.
--
-- The types are the ones Hibernate derives from GameRound (NUMERIC(38,2),
-- BOOLEAN, and TIMESTAMP for the java.util.Date, like games.settled_at in V95),
-- so ddl-auto has nothing to alter. Guarded like V115: on a fresh database
-- Hibernate creates game_rounds after Flyway has run, already carrying these.
DO $$
BEGIN
    IF to_regclass('public.game_rounds') IS NOT NULL THEN
        ALTER TABLE game_rounds ADD COLUMN IF NOT EXISTS stake_amount NUMERIC(38, 2);
        ALTER TABLE game_rounds ADD COLUMN IF NOT EXISTS rake_amount NUMERIC(38, 2);
        ALTER TABLE game_rounds ADD COLUMN IF NOT EXISTS settled BOOLEAN;
        ALTER TABLE game_rounds ADD COLUMN IF NOT EXISTS settled_at TIMESTAMP;

        IF to_regclass('public.games') IS NOT NULL THEN
            UPDATE game_rounds r
            SET stake_amount = g.stake_amount,
                rake_amount  = g.rake_amount,
                settled      = g.settled,
                settled_at   = g.settled_at
            FROM games g
            WHERE r.game_id = g.id
              AND r.number = g.current_round_number
              AND g.stake_amount IS NOT NULL
              AND r.stake_amount IS NULL;
        END IF;
    END IF;
END $$;
