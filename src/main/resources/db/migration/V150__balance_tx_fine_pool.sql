-- The Tribunal fine pool: three balance movements, and where the fine is
-- recorded (EG-667).
--
-- The moderator screen has told candidates in writing since it shipped that
-- "Moderators earn a share of confirmed-case fines", and the mockup prints the
-- figure on a moderator's own card. There was no fine: a guilty verdict clawed
-- back exactly what it paid the victim -- often less, the platform covering the
-- rest -- and the five people who read the evidence were paid nothing. The pool
-- is FAIRPLAY_FINE, charged on top of the clawback and out of whatever is left
-- after it; MODERATOR_FEE is one reviewer's share of it; FAIRPLAY_FINE_RETURN
-- gives it back when an appeal overturns the verdict.
--
-- Hibernate wrote `balance_transactions_type_check` once and does not widen it,
-- so without the CHECK below every one of those inserts fails -- and what fails
-- to be written is a money movement. BalanceTxTypeCheckMigrationTest asserts
-- against BalanceTxType.entries rather than a literal list, and its
-- LATEST_WIDENING pointer moves to this file in the same change.
--
-- Not escrow: `heldByUser` and the open-escrow count replay only GAME_RESERVE
-- and GAME_RESERVE_RELEASE, and none of the three touches either.
--
-- The two `fairplay_refunds` columns are the receipt. `fine_collected_amount`
-- is what the fine actually took (0 when the account had nothing, and the
-- default for every row written before this), and `fine_returned_at` is the
-- stamp that makes giving it back a conditional update the database decides --
-- the same shape `clawback_returned_at` uses, so a replayed overturn can never
-- return one fine twice.
--
-- `numeric(38, 2)` rather than the `(19, 2)` the rest of this table was
-- written with, because that is the width Hibernate maps a BigDecimal to:
-- every narrower money column in the schema is a line in
-- hibernate-type-drift.txt, and a new one is a defect to pin rather than a
-- column to get right the first time.
--
-- Columns are also created by Hibernate (ddl-auto=update); recreated with the
-- full current value set, guarded and idempotent.

DO $$
BEGIN
    IF to_regclass('public.balance_transactions') IS NOT NULL THEN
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
                'CANCEL_PENALTY',
                'FAIRPLAY_CLAWBACK_RETURN',
                'FAIRPLAY_FINE',
                'MODERATOR_FEE',
                'FAIRPLAY_FINE_RETURN'
            ));
    END IF;

    IF to_regclass('public.fairplay_refunds') IS NOT NULL THEN
        ALTER TABLE fairplay_refunds
            ADD COLUMN IF NOT EXISTS fine_collected_amount numeric(38, 2) NOT NULL DEFAULT 0;

        ALTER TABLE fairplay_refunds
            ADD COLUMN IF NOT EXISTS fine_returned_at TIMESTAMP;
    END IF;
END $$;
