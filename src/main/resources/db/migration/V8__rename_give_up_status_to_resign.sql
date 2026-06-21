-- GameStatus.GIVE_UP was renamed to RESIGN. The status is persisted as the enum
-- name (@Enumerated(EnumType.STRING)) in both the live and history tables.
--
-- Hibernate generates a CHECK constraint per enum column enumerating the allowed
-- names. On an existing database that constraint still lists the old GIVE_UP (and
-- not RESIGN), and Flyway runs before Hibernate reconciles the schema — so we must
-- drop the stale constraints, migrate the data, then re-add them with RESIGN.
--
-- Each block is guarded because on a fresh database these tables are created later
-- by Hibernate (ddl-auto=update), which will emit the up-to-date constraint itself.
DO $$
DECLARE
    con RECORD;
BEGIN
    -- Drop any CHECK constraint still enumerating the old GIVE_UP value.
    FOR con IN
        SELECT conrelid::regclass::text AS table_name, conname
        FROM pg_constraint
        WHERE contype = 'c'
          AND pg_get_constraintdef(oid) LIKE '%GIVE_UP%'
    LOOP
        EXECUTE format('ALTER TABLE %s DROP CONSTRAINT %I', con.table_name, con.conname);
    END LOOP;

    IF to_regclass('public.games') IS NOT NULL THEN
        UPDATE games SET status = 'RESIGN' WHERE status = 'GIVE_UP';

        ALTER TABLE games ADD CONSTRAINT games_status_check CHECK (status IN (
            'WAITING_FOR_OPPONENT', 'START', 'PROGRESS', 'FINISH', 'TIMEOUT',
            'OFFER_DRAW', 'DRAW', 'RESIGN', 'OFFER_REVERT_MOVE', 'REVERT_MOVE',
            'OFFER_REMATCH', 'CANCEL'
        ));
    END IF;

    IF to_regclass('public.game_rounds') IS NOT NULL THEN
        UPDATE game_rounds SET status = 'RESIGN' WHERE status = 'GIVE_UP';

        ALTER TABLE game_rounds ADD CONSTRAINT game_rounds_status_check CHECK (status IN (
            'WAITING_FOR_OPPONENT', 'START', 'PROGRESS', 'FINISH', 'TIMEOUT',
            'OFFER_DRAW', 'DRAW', 'RESIGN', 'OFFER_REVERT_MOVE', 'REVERT_MOVE',
            'OFFER_REMATCH', 'CANCEL'
        ));
    END IF;
END $$;
