-- The end of the paid-puzzle payout review, told (EG-824): a winner whose
-- winnings waited on fair-play review hears when they are credited, by the
-- automatic check or an admin, or refused. `notifications.type` gains
-- PUZZLE_PAYOUT_CREDITED and PUZZLE_PAYOUT_REFUSED.
--
-- Hibernate writes this CHECK once and never widens it, so without this the
-- insert fails and the notification is silently never delivered.
-- NotificationTypeCheckMigrationTest runs this file as the latest widening and
-- asserts against the enum.
--
-- The CHECK is recreated with the full current value set; idempotent, and
-- guarded so the chain stays runnable from an empty database.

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
            'KYC_REJECTED',
            'LOBBY_GAME_OUTBID',
            'PUZZLE_PAYOUT_CREDITED',
            'PUZZLE_PAYOUT_REFUSED'
        ));
END $$;
