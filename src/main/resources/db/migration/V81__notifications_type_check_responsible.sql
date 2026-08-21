-- Widen notifications.type for the two responsible-gaming notices:
-- RESPONSIBLE_LIMIT_RAISED and RESPONSIBLE_BREAK_ENDED.
--
-- Hibernate does not widen the constraint when an enum gains a value, so
-- without this every insert of one of them fails on the check constraint and
-- the notice is silently never persisted. That failure mode matters more here
-- than usual: both types are deliberately left out of NotificationCategory so
-- they are always delivered regardless of preferences, and a compliance message
-- with no record anywhere is the one outcome that is not acceptable.
--
-- Tenth widening of this constraint
-- (V13/V14/V15/V20/V21/V29/V50/V72/V74/V79).
--
-- Recreated with the full current value set; idempotent.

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
        'RESPONSIBLE_BREAK_ENDED'
    ));
