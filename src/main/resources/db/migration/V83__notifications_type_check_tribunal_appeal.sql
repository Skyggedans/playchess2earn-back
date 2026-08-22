-- Widen notifications.type for TRIBUNAL_APPEAL_DECIDED.
--
-- Hibernate does not widen the constraint when an enum gains a value, so without
-- this every insert of the new type fails on the check constraint and the notice
-- is silently never persisted. Here that would mean the appeal decision reaching
-- nobody: it is the one notification the appeal screen promises in writing
-- ("You'll get the decision by email and on this page"), and for a permanently
-- locked player it is the only thing that brings them back to read it.
--
-- Eleventh widening of this constraint
-- (V13/V14/V15/V20/V21/V29/V50/V72/V74/V79/V81).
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
