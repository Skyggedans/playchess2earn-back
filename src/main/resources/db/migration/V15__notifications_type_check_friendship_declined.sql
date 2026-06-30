-- Widen the notifications.type CHECK constraint for the new FRIENDSHIP_DECLINED
-- value (sent to the requester when their friend request is declined). Hibernate
-- does not widen the constraint for added enum values, so without this the insert
-- fails with a check-constraint violation and the notification is never
-- persisted. Recreate it with the full current value set. Idempotent.
ALTER TABLE notifications DROP CONSTRAINT IF EXISTS notifications_type_check;

ALTER TABLE notifications ADD CONSTRAINT notifications_type_check
    CHECK (type IN (
        'INVITE_TO_GAME',
        'GAME_ACCEPTED',
        'FRIENDSHIP_REQUESTED',
        'FRIENDSHIP_ACCEPTED',
        'FRIENDSHIP_REMOVED',
        'FRIENDSHIP_DECLINED'
    ));
