-- EG-510: how often each incomplete event publication has been resubmitted.
--
-- Modulith 1.4 keeps no count of its own: its replay at boot re-ran every
-- incomplete row at every start, a row that always fails included, for good.
-- Resubmission is a scheduled job now, and this is its bookkeeping, one row
-- per publication it has tried:
--
-- * a resubmission is taken by one conditional upsert (`attempts + 1` only
--   when the last one is older than the job's threshold), so two replicas
--   passing at once cannot both run it, whatever ShedLock does (EG-530);
-- * at `attempts` = the limit and still incomplete a threshold later, the
--   publication is dead: `dead_at` is set once, it is never resubmitted again,
--   and the row in event_publication stays for an admin to read and delete.
--
-- No foreign key: Modulith deletes a completed publication (completion-mode
-- DELETE) while a claim may be inserting, and the job forgets the rows whose
-- publication is gone instead.
CREATE TABLE IF NOT EXISTS event_publication_attempts (
    publication_id  UUID PRIMARY KEY,
    attempts        INTEGER NOT NULL,
    last_attempt_at TIMESTAMP WITH TIME ZONE NOT NULL,
    dead_at         TIMESTAMP WITH TIME ZONE
);
