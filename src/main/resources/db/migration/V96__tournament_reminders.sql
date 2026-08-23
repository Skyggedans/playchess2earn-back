-- "Remind me" on a tournament you have not entered.
--
-- The starts-soon nudge already goes to entrants, read off the roster. A
-- watcher on the Watch hub's quiet-hours schedule is not on any roster, so
-- without a list of their own the only way to be reminded about an event was to
-- buy a seat at it first.
--
-- Shaped like tournament_players, its sibling: same id strategy, same
-- unique-pair constraint, same reference style.
--
-- Also created by Hibernate (ddl-auto=update); guarded + idempotent.
DO $$
BEGIN
    IF to_regclass('public.tournaments') IS NOT NULL AND to_regclass('public.users') IS NOT NULL THEN
        CREATE TABLE IF NOT EXISTS tournament_reminders (
            id            BIGSERIAL   PRIMARY KEY,
            tournament_id VARCHAR(16) NOT NULL REFERENCES tournaments(id),
            user_id       BIGINT      NOT NULL REFERENCES users(id),
            created_at    TIMESTAMP,
            updated_at    TIMESTAMP,
            CONSTRAINT uq_tournament_reminders UNIQUE (tournament_id, user_id)
        );

        -- Backs the schedule's per-viewer "reminded" flag, which asks by user.
        CREATE INDEX IF NOT EXISTS idx_tournament_reminders_user
            ON tournament_reminders(user_id);
    END IF;
END $$;
