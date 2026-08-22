-- Widen notifications.type for FAIRPLAY_REFUND_PAID.
--
-- Hibernate does not widen the constraint when an enum gains a value, so without
-- this every insert of the new type fails on the check constraint and the notice
-- is silently never persisted. Here that would mean money landing on somebody's
-- balance, weeks after a game they had written off, with no explanation anywhere
-- of where it came from.
--
-- Twelfth widening of this constraint
-- (V13/V14/V15/V20/V21/V29/V50/V72/V74/V79/V81/V83).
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
        'RESPONSIBLE_BREAK_ENDED'
    ));
