-- Widen notifications.type for AUTO_WITHDRAWAL_PAUSED.
--
-- Hibernate does not widen the constraint when an enum gains a value, so
-- without this the insert fails with a check-constraint violation and the
-- notification is silently never persisted — which here means a player whose
-- standing instruction just got switched off learns about it only from a
-- withdrawal that never arrives, not from the product. Eighth widening of
-- this constraint (V13/V14/V15/V20/V21/V29/V50/V72).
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
        'AUTO_WITHDRAWAL_PAUSED'
    ));
