-- Widen notifications.type for the two sponsorship notices: somebody was added
-- to a brand's team, and a tournament their brand funded has settled.
--
-- The thirteenth widening of this constraint. Hibernate writes it once and
-- never touches it again, so a new NotificationType whose migration is
-- forgotten makes every insert of it fail — and what fails to be written is the
-- only record that the thing happened at all.
--
-- NotificationTypeCheckMigrationTest asserts against NotificationType.entries
-- rather than a literal list, and its Flyway target moves to 94 in the same
-- change. A target left behind keeps the test green while production rejects
-- the insert, which is the specific failure that test exists to prevent.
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
            'SPONSORSHIP_SETTLED'
        ));
END $$;
