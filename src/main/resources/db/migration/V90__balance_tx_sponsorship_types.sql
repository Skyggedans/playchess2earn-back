-- Widen balance_transactions.type for the two sponsorship movements: the prize
-- contribution a brand actually spent, and the platform's fee on a campaign.
--
-- Hibernate wrote this CHECK once and does not widen it, so without this both
-- inserts fail and a settled sponsored tournament would leave the brand's
-- escrow released but never charged. BalanceTxTypeCheckMigrationTest asserts
-- against BalanceTxType.entries rather than a literal list, and its Flyway
-- target moves to 90 in the same change — a target left behind would keep the
-- test green while production rejected the insert.
--
-- WHY ONLY TWO VALUES, AND NO SPONSORSHIP_REFUND
--
-- The obvious third value would be one for the boost that came back. It must
-- not exist. `heldByUser` computes outstanding escrow by summing rows of type
-- GAME_RESERVE and GAME_RESERVE_RELEASE *regardless of reference type*, so a
-- bespoke release value would be invisible to it, and the "no escrow left"
-- idempotency guard — which every module settling a pot relies on — would start
-- reading a released hold as still outstanding. The refund therefore rides
-- GAME_RESERVE_RELEASE, exactly like any other release.
--
-- SPONSORSHIP_FEE is a debit with no counterparty row, the same implicit house
-- cut settle() and settlePot() already take. Nothing is invented to receive it.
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
            'SPONSORSHIP_FEE'
        ));
END $$;
