-- Widen the notifications.type CHECK for AUTO_WITHDRAWAL_FILED and
-- AUTO_WITHDRAWAL_APPROVED.
--
-- Hibernate does not widen the constraint when an enum gains a value, so
-- without this the insert fails with a check-constraint violation and the
-- notification is silently never persisted — which here means a withdrawal
-- filed on a schedule that its owner is never told about. Seventh widening of
-- this constraint (V13/V14/V15/V20/V21/V29/V50). Folds what was originally a
-- separate V73 for AUTO_WITHDRAWAL_APPROVED: both values landed on the same
-- unreleased branch, so one widening covers both.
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
