-- Widen balance_transactions.type for the cancel penalty (EG-528).
--
-- The penalty -- `money.cancel-penalty`, charged for an abort and for a round
-- voided against its no-show (EG-492) -- was written as COMMISSION with no
-- reference, so nothing told it from the house's fee on a win, and nothing
-- tied it to the game it was charged for. It is CANCEL_PENALTY now, under
-- reference LobbyGame/<game id>. Rows written before stay COMMISSION: the
-- ledger is only ever appended to.
--
-- Hibernate wrote this CHECK once and does not widen it, so without this every
-- penalty fails at the insert -- after the stakes it follows have been
-- refunded. BalanceTxTypeCheckMigrationTest asserts against
-- BalanceTxType.entries rather than a literal list, and its Flyway target
-- moves to 133 in the same change.
--
-- Not escrow: `heldByUser` and the open-escrow count replay only GAME_RESERVE
-- and GAME_RESERVE_RELEASE, and a penalty under a game's reference changes
-- neither.
--
-- Recreated with the full current value set; guarded and idempotent.

DO $$
BEGIN
    IF to_regclass('public.balance_transactions') IS NULL THEN
        RETURN;
    END IF;

    ALTER TABLE balance_transactions DROP CONSTRAINT IF EXISTS balance_transactions_type_check;

    ALTER TABLE balance_transactions ADD CONSTRAINT balance_transactions_type_check
        CHECK (type IN (
            'CRYPTO_DEPOSIT',
            'CRYPTO_WITHDRAWAL',
            'FIAT_DEPOSIT',
            'FIAT_WITHDRAWAL',
            'GAME_RESERVE',
            'GAME_RESERVE_RELEASE',
            'GAME_WIN',
            'GAME_LOSS',
            'PUZZLE_WIN',
            'PUZZLE_LOSS',
            'TOURNAMENT_WIN',
            'TOURNAMENT_LOSS',
            'COMMISSION',
            'REFERRAL_BONUS',
            'ADJUSTMENT',
            'FAIRPLAY_CLAWBACK',
            'FAIRPLAY_REFUND',
            'SPONSORSHIP_SPEND',
            'SPONSORSHIP_FEE',
            'MISSION_REWARD',
            'MODERATOR_BOND_SLASHED',
            'CANCEL_PENALTY'
        ));
END $$;
