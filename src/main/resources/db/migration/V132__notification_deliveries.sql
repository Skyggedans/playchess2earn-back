-- EG-544: one row per notification delivered, keyed by what makes it that
-- notification: `<type>:<recipient>:<natural key>` -- a friend request's row
-- id, a deposit's id, a game's round.
--
-- A notification listener can run twice for one event: Modulith marks a
-- publication complete in a transaction of its own, after the listener's has
-- committed, so a replica that stops in between leaves it to EG-510's
-- resubmission job. Each delivery inserts its key first, in the listener's
-- transaction, with ON CONFLICT DO NOTHING, and delivers (the bell row, the
-- e-mail, the device push) only if the row went in. A delivery that rolls
-- back takes its key with it, so the retry delivers.
--
-- Kept a day: a publication is dead after five resubmissions, about half an
-- hour (EG-510), so nothing older can come round again.
CREATE TABLE IF NOT EXISTS notification_deliveries (
    dedup_key  TEXT PRIMARY KEY,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_notification_deliveries_created_at ON notification_deliveries (created_at);
