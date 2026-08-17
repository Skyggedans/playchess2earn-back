-- Advance every Hibernate id sequence that has fallen behind its table.
--
-- Symptom: an insert fails with
--   duplicate key value violates unique constraint "<table>_pkey"
-- on a table that has existed for a while. The first write after the drift is
-- the only thing that reveals it, so a table can look healthy for months.
--
-- Cause: rows were created under one id strategy (a serial/identity column,
-- using <table>_id_seq) and Hibernate now allocates under another (a sequence
-- generator named <table>_seq, created fresh at 1). The two disagree, and the
-- generator hands out ids that already exist.
--
-- Observed on the dev database across eight tables, including `puzzles`
-- (sequence at 0 against max(id) 220) and `crypto_withdrawals` — a money path.
-- `tribunal_cases` was the one that surfaced it: every new case, from any route
-- into the Tribunal, died on a duplicate key.
--
-- This is a repair, not a redesign: it makes the generators consistent with the
-- data. The strategy question -- whether these should be identity columns or
-- sequence generators -- is left as it is, deliberately, because changing it
-- would rewrite id allocation for 40 tables in a migration whose only job is to
-- stop the collisions.
--
-- Idempotent: a sequence already ahead of its table is left alone, so this is a
-- no-op on a healthy database and safe to re-run.
DO $$
DECLARE
    rec        RECORD;
    max_id     bigint;
    seq_value  bigint;
BEGIN
    FOR rec IN
        SELECT s.sequencename AS seq,
               left(s.sequencename, length(s.sequencename) - 4) AS tbl,
               s.last_value
        FROM pg_sequences s
        WHERE s.schemaname = 'public'
          AND s.sequencename LIKE '%\_seq'
          AND s.sequencename NOT LIKE '%\_id\_seq'
    LOOP
        -- Only tables that exist and carry an integer `id`.
        IF to_regclass('public.' || quote_ident(rec.tbl)) IS NULL THEN
            CONTINUE;
        END IF;

        IF NOT EXISTS (
            SELECT 1 FROM information_schema.columns
            WHERE table_schema = 'public'
              AND table_name = rec.tbl
              AND column_name = 'id'
              AND data_type IN ('bigint', 'integer', 'smallint')
        ) THEN
            CONTINUE;
        END IF;

        EXECUTE format('SELECT COALESCE(max(id), 0) FROM %I', rec.tbl) INTO max_id;

        seq_value := COALESCE(rec.last_value, 0);

        -- Behind or level with the data: the next allocation would collide.
        -- Setting the sequence to max(id) is enough for either Hibernate pooled
        -- optimizer — both allocate strictly above the value they read.
        IF max_id > 0 AND seq_value <= max_id THEN
            RAISE NOTICE 'advancing %: % -> %', rec.seq, seq_value, max_id;
            PERFORM setval(quote_ident(rec.seq), max_id);
        END IF;
    END LOOP;
END $$;
