-- Widen balance_transactions.type for a slashed moderator bond.
--
-- Hibernate wrote this CHECK once and does not widen it, so without this a
-- retirement below the published accuracy floor fails at the insert — after the
-- escrow has already been released, which is the worst possible half-way point.
-- BalanceTxTypeCheckMigrationTest asserts against BalanceTxType.entries rather
-- than a literal list, and its Flyway target moves to 101 in the same change; a
-- target left behind would keep the test green while production rejected the
-- insert.
--
-- WHY THERE IS NO MODERATOR_BOND_RETURNED
--
-- Same reason V90 and V97 give for their absent refund values: `heldByUser` sums
-- GAME_RESERVE and GAME_RESERVE_RELEASE regardless of reference type, so a
-- bespoke release value would be invisible to it and the "no escrow left"
-- idempotency guard every settling module relies on would start reading a
-- released hold as still outstanding. A returned bond rides
-- GAME_RESERVE_RELEASE like any other release.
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
            'MODERATOR_BOND_SLASHED'
        ));
END $$;
