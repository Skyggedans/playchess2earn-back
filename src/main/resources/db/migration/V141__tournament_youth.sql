-- A tournament can be an event for junior players (EG-602, gate 2 of the
-- sponsor zone). Only a brand carried for all ages may sponsor one, and no
-- money mission may run on it. Those rules are the sponsor module's to apply;
-- this column is what they read.
--
-- tournaments.youth: set at create and never changed afterwards. NOT NULL
-- DEFAULT FALSE, so every tournament that exists today is an ordinary event,
-- and so is a row inserted by anything that does not know the column. The
-- entity declares it too; Flyway runs before ddl-auto, so the migration adds
-- it rather than leaving it to Hibernate.
--
-- Nothing is backfilled: no existing event was made for juniors.
--
-- Guarded and idempotent, like V139 and V140.

DO $$
BEGIN
    IF to_regclass('public.tournaments') IS NULL THEN
        RETURN;
    END IF;

    ALTER TABLE tournaments ADD COLUMN IF NOT EXISTS youth BOOLEAN NOT NULL DEFAULT FALSE;
END $$;
