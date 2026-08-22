-- Widen balance_transactions.type for the two fair-play movements a guilty
-- Tribunal verdict now produces: FAIRPLAY_CLAWBACK (off the convicted player)
-- and FAIRPLAY_REFUND (to the player they beat).
--
-- Hibernate wrote this CHECK once and does not widen it, so without this both
-- inserts fail and the money silently never moves. This constraint has been
-- widened three times before (V38/V46/V49) with no test guarding it; the
-- accompanying BalanceTxTypeCheckMigrationTest fixes that, asserting against
-- BalanceTxType.entries rather than a literal list, so the next value that is
-- added without a widening breaks the build instead of a payout.
--
-- No third value for the platform's share of the refund. When the clawback comes
-- up short the platform covers the rest, and that is visible as credited minus
-- debited -- the same way settlePot's rake is. fairplay_refunds.platform_covered_amount
-- (V85) is where it is recorded per case.
--
-- Recreated with the full current value set; idempotent.

-- Guarded, unlike V38/V46/V49 before it: those ran against a schema where
-- Hibernate had certainly already created the table. A bare ALTER aborts the
-- whole migration when it has not, which makes every migration downstream of it
-- unrunnable in isolation. Same to_regclass wrapper as V61/V82/V84.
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
            'FAIRPLAY_REFUND'
        ));
END $$;
