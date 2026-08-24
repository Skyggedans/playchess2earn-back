-- Widen notifications.type for a direct message.
--
-- The fourteenth widening of this constraint. Hibernate writes it once and
-- never touches it again, so a new NotificationType whose migration is
-- forgotten makes every insert of it fail — and what fails to be written is the
-- only record that the thing happened at all.
--
-- NotificationTypeCheckMigrationTest asserts against NotificationType.entries
-- rather than a literal list, and its Flyway target moves to 103 in the same
-- change; a target left behind keeps the test green while production rejects
-- the insert.
--
-- The row itself is heavily debounced: written only when a thread goes from
-- all-read to has-unread, and deleted again the moment that thread is read. So
-- this constraint gates far fewer inserts than the traffic suggests — but the
-- ones it gates are the only trace a message ever arrived.
--
-- Recreated with the full current value set; guarded and idempotent.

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
            'DIRECT_MESSAGE'
        ));
END $$;
