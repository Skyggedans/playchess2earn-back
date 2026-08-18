-- Widen the notifications.type CHECK for AUTO_WITHDRAWAL_APPROVED.
--
-- Hibernate does not widen the constraint when an enum gains a value, so
-- without this the insert fails with a check-constraint violation and the
-- notification is silently never persisted — same failure V72 closed for
-- AUTO_WITHDRAWAL_FILED, now repeated for the auto-approved case that carries
-- honest copy instead of an unconditional "awaiting review". Eighth widening
-- of this constraint (V13/V14/V15/V20/V21/V29/V50/V72).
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
        'AUTO_WITHDRAWAL_APPROVED'
    ));
