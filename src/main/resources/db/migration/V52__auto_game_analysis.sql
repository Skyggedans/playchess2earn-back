-- Post-game analysis now runs by itself on every concluded staked round, rather
-- than only when somebody opens the analysis screen. Three columns and three
-- indexes carry that.
--
-- 1) game_analyses.engine_version — the engine already returns it and we already
--    threw it away. Fair-play scoring compares a player's games against each
--    other, and an engine upgrade shifts every accuracy and match rate; without
--    the build on the row there is no way to refuse to mix them.
--
-- 2) game_analyses.attempts — the sweep re-queues FAILED rounds, so a
--    permanently unanalysable game would be retried forever without a counter.
--    NOT NULL DEFAULT 0 so existing rows join the scheme with a clean slate.
--
-- 3) game_analyses.source — whether a viewer or the automatic pass asked for it.
--    Deliberately no CHECK: it is informational and expected to gain members,
--    and ddl-auto=update only ever adds constraints, never widens them. That is
--    what cost notifications.type six separate migrations.
--
-- Indexes: recoverPendingAnalyses() filters on status, the sweep walks
-- game_rounds by ended_at, and the pre-game rating lookup hits rating_history by
-- game_id — which, despite being one row per rated game, had no index at all.
--
-- Guarded because on a fresh database Hibernate creates these tables after
-- Flyway has run, already in their final shape.
DO $$
BEGIN
    IF to_regclass('public.game_analyses') IS NOT NULL THEN
        ALTER TABLE game_analyses ADD COLUMN IF NOT EXISTS engine_version VARCHAR(255);
        ALTER TABLE game_analyses ADD COLUMN IF NOT EXISTS attempts INTEGER NOT NULL DEFAULT 0;
        ALTER TABLE game_analyses ADD COLUMN IF NOT EXISTS source VARCHAR(255);

        CREATE INDEX IF NOT EXISTS idx_game_analyses_status
            ON game_analyses (status);
    END IF;

    IF to_regclass('public.game_rounds') IS NOT NULL THEN
        CREATE INDEX IF NOT EXISTS idx_game_rounds_ended_at
            ON game_rounds (ended_at);
    END IF;

    IF to_regclass('public.rating_history') IS NOT NULL THEN
        CREATE INDEX IF NOT EXISTS idx_rating_history_game
            ON rating_history (game_id);
    END IF;
END $$;
