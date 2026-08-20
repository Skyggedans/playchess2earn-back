-- Widen notifications.type for the five types the notification centre needs:
-- YOUR_MOVE, TOURNAMENT_STARTING, GAME_STAKE_WON, GAME_STAKE_LOST and
-- DEPOSIT_CREDITED.
--
-- Hibernate does not widen the constraint when an enum gains a value, so
-- without this every insert of one of them fails with a check-constraint
-- violation and the notification is silently never persisted. The first two
-- matter twice over: "Your move" and "Tournament starting" have been rows in
-- the Settings matrix with no notification type behind them since the matrix
-- shipped, so these are the values that finally make those switches govern
-- something. Ninth widening of this constraint
-- (V13/V14/V15/V20/V21/V29/V50/V72/V74).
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
        'DEPOSIT_CREDITED'
    ));
