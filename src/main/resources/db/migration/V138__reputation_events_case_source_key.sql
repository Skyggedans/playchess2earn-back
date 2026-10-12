-- One reputation event per tribunal case and source (EG-531): a verdict's
-- penalty (TRIBUNAL) once, an overturn's correction (SYSTEM, under the
-- appeal's case id) once. The resolution of a case is serialised on its row
-- now; this is the backstop, so a second penalty for one case can never be
-- written however it is reached. Events with no case (AUTO, most SYSTEM)
-- never collide: a unique key keeps NULLs distinct.
--
-- Declared on the entity under the same name, so Hibernate finds it and adds
-- nothing. Guarded: on a fresh database the bootstrap callback has created
-- the table by now, and V27 creates it otherwise.
DO $$
BEGIN
    IF to_regclass('public.reputation_events') IS NULL THEN
        RETURN;
    END IF;

    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
        WHERE conname = 'uq_reputation_events_case_source'
          AND conrelid = 'public.reputation_events'::regclass
    ) THEN
        ALTER TABLE reputation_events
            ADD CONSTRAINT uq_reputation_events_case_source UNIQUE (case_id, source);
    END IF;
END $$;
