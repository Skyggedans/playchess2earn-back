-- Paid puzzle results feed the fair-play pipeline (EG-818).
--
-- puzzle_attempts.clock_drift_ms keeps the widest gap between the client's
-- stopwatch and the server's on an attempt, which until now was only logged.
--
-- puzzle_session_players.risk_score / risk_reasons keep each player's
-- fair-play reading (0..100 and its reasons) when a paid session settles,
-- scored over their rolling window of paid attempts.
--
-- fairplay_reports.source tells a paid puzzle session's report from a chess
-- round's: every game window and count reads GAME rows only, so puzzle
-- evidence never averages into a game reading. held_until / cleared_at are a
-- puzzle report's payout hold: it holds withdrawals until then, unless a
-- person clears it first. Every report already written is a game's.
DO $$
BEGIN
    IF to_regclass('public.puzzle_attempts') IS NOT NULL THEN
        ALTER TABLE puzzle_attempts ADD COLUMN IF NOT EXISTS clock_drift_ms BIGINT;
    END IF;

    IF to_regclass('public.puzzle_session_players') IS NOT NULL THEN
        ALTER TABLE puzzle_session_players ADD COLUMN IF NOT EXISTS risk_score INTEGER;
        ALTER TABLE puzzle_session_players ADD COLUMN IF NOT EXISTS risk_reasons VARCHAR(255);
    END IF;

    IF to_regclass('public.fairplay_reports') IS NOT NULL THEN
        ALTER TABLE fairplay_reports ADD COLUMN IF NOT EXISTS source VARCHAR(16) NOT NULL DEFAULT 'GAME';
        ALTER TABLE fairplay_reports ADD COLUMN IF NOT EXISTS held_until TIMESTAMP(6);
        ALTER TABLE fairplay_reports ADD COLUMN IF NOT EXISTS cleared_at TIMESTAMP(6);

        CREATE INDEX IF NOT EXISTS idx_fairplay_reports_puzzle_hold
            ON fairplay_reports (user_id, held_until)
            WHERE source = 'PUZZLE' AND cleared_at IS NULL;
    END IF;
END $$;
