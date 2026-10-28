-- The boost panel's own promise, kept (EG-372): "another player can boost past
-- you. We'll tell you if you slip, so you can decide whether to top up."
-- Nothing told them. `notifications.type` gains LOBBY_GAME_OUTBID, the notice
-- to a player whose paid-for place in the waiting list was taken.
--
-- Hibernate writes this CHECK once and never widens it, so without this the
-- insert fails and the notification is silently never delivered — the failure
-- mode that has cost this project twelve previous migrations.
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
            'LOBBY_GAME_OUTBID'
        ));
END $$;
