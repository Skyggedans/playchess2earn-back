-- An engine verdict overturned on appeal gives the accused back what it clawed
-- back (EG-571). Owner decision, 2026-10-14: the platform returns
-- fairplay_refunds.clawed_back_amount to the accused; the victim keeps the
-- refund and the rating credited back, and nobody innocent is debited.
--
-- Three things, each guarded so the chain stays runnable from an empty
-- database and every block can be run on its own:
--
-- 1. fairplay_refunds.clawback_returned_at: when the clawback went back. Null
--    while the verdict stands, and for good when nothing was clawed back. The
--    return is stamped by a conditional update, so it happens once however the
--    overturn is retried. The entity declares the column too; Flyway runs
--    before ddl-auto, so the migration adds it rather than leaving it to
--    Hibernate.
-- 2. balance_transactions.type gains FAIRPLAY_CLAWBACK_RETURN, the ledger row
--    of that return, under the original case's reference.
-- 3. notifications.type gains FAIRPLAY_VERDICT_OVERTURNED, the notice to the
--    player on the other side of the board.
--
-- Hibernate writes both CHECKs once and never widens them, so without (2) and
-- (3) the return and the notice would fail at the insert.
-- BalanceTxTypeCheckMigrationTest and NotificationTypeCheckMigrationTest run
-- this file as the latest widening of each and assert against the enums.
--
-- Both CHECKs are recreated with the full current value set; idempotent.

DO $$
BEGIN
    IF to_regclass('public.fairplay_refunds') IS NULL THEN
        RETURN;
    END IF;

    ALTER TABLE fairplay_refunds ADD COLUMN IF NOT EXISTS clawback_returned_at TIMESTAMP;
END $$;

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
            'CANCEL_PENALTY',
            'FAIRPLAY_CLAWBACK_RETURN'
        ));
END $$;

DO $$
BEGIN
    IF to_regclass('public.notifications') IS NULL THEN
        RETURN;
    END IF;

    ALTER TABLE notifications DROP CONSTRAINT IF EXISTS notifications_type_check;

    ALTER TABLE notifications ADD CONSTRAINT notifications_type_check
        CHECK (type IN (
            'INVITE_TO_GAME',
            'GAME_ACCEPTED',
            'GAME_DECLINED',
            'FRIENDSHIP_REQUESTED',
            'FRIENDSHIP_ACCEPTED',
            'FRIENDSHIP_REMOVED',
            'FRIENDSHIP_DECLINED',
            'FOLLOWED',
            'TRIBUNAL_VERDICT',
            'TRIBUNAL_CASE_OPENED',
            'TRIBUNAL_APPEAL_DECIDED',
            'FAIRPLAY_REFUND_PAID',
            'FAIRPLAY_VERDICT_OVERTURNED',
            'TOURNAMENT_GAME_READY',
            'TOURNAMENT_PRIZE_WON',
            'AUTO_WITHDRAWAL_FILED',
            'AUTO_WITHDRAWAL_APPROVED',
            'AUTO_WITHDRAWAL_PAUSED',
            'YOUR_MOVE',
            'TOURNAMENT_STARTING',
            'GAME_STAKE_WON',
            'GAME_STAKE_LOST',
            'DEPOSIT_CREDITED',
            'RESPONSIBLE_LIMIT_RAISED',
            'RESPONSIBLE_BREAK_ENDED',
            'SPONSOR_INVITE',
            'SPONSORSHIP_SETTLED',
            'DIRECT_MESSAGE',
            'KYC_APPROVED',
            'KYC_REJECTED'
        ));
END $$;
