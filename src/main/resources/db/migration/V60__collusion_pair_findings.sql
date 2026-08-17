-- Pair findings: win-trading between two accounts.
--
-- Reuses `collusion_findings` rather than a second table, because a finding is a
-- finding whatever noticed it — same review workflow, same admin queue, same
-- statuses. The round columns stay null for a pair and the pair columns stay
-- null for a round.
--
-- Every measurement is its own column, as with the round findings: an admin
-- ending somebody's account has to see the working, and re-judging after a
-- threshold change needs the measurements rather than the conclusions.
--
-- `net_flow_usd` and `net_flow_ratio` stay NULL for as long as `money.enforce`
-- is false — with settlement off there are no GAME_WIN/GAME_LOSS rows at all.
-- Null rather than zero is the point: an absent signal must not read as an
-- innocent one.
DO $$
BEGIN
    IF to_regclass('public.collusion_findings') IS NOT NULL THEN
        ALTER TABLE collusion_findings ADD COLUMN IF NOT EXISTS user_a_id       BIGINT;
        ALTER TABLE collusion_findings ADD COLUMN IF NOT EXISTS user_b_id       BIGINT;
        ALTER TABLE collusion_findings ADD COLUMN IF NOT EXISTS boards          INTEGER;
        ALTER TABLE collusion_findings ADD COLUMN IF NOT EXISTS distinct_games  INTEGER;
        ALTER TABLE collusion_findings ADD COLUMN IF NOT EXISTS concentration   DOUBLE PRECISION;
        ALTER TABLE collusion_findings ADD COLUMN IF NOT EXISTS challenge_share DOUBLE PRECISION;
        ALTER TABLE collusion_findings ADD COLUMN IF NOT EXISTS result_z        DOUBLE PRECISION;
        ALTER TABLE collusion_findings ADD COLUMN IF NOT EXISTS draw_share      DOUBLE PRECISION;
        ALTER TABLE collusion_findings ADD COLUMN IF NOT EXISTS throw_z         DOUBLE PRECISION;
        ALTER TABLE collusion_findings ADD COLUMN IF NOT EXISTS acpl_in_pair    INTEGER;
        ALTER TABLE collusion_findings ADD COLUMN IF NOT EXISTS acpl_baseline   INTEGER;
        ALTER TABLE collusion_findings ADD COLUMN IF NOT EXISTS baseline_rounds INTEGER;
        ALTER TABLE collusion_findings ADD COLUMN IF NOT EXISTS net_flow_usd    NUMERIC(19, 2);
        ALTER TABLE collusion_findings ADD COLUMN IF NOT EXISTS net_flow_ratio  DOUBLE PRECISION;
        ALTER TABLE collusion_findings ADD COLUMN IF NOT EXISTS link_weight     DOUBLE PRECISION;
        ALTER TABLE collusion_findings ADD COLUMN IF NOT EXISTS risk            DOUBLE PRECISION;
        ALTER TABLE collusion_findings ADD COLUMN IF NOT EXISTS reason          VARCHAR(255);
    END IF;
END $$;

-- One live finding per pair per model version. Partial, because the round
-- findings leave both columns null and NULLs are distinct in a unique index.
CREATE UNIQUE INDEX IF NOT EXISTS uq_collusion_findings_pair
    ON collusion_findings (type, user_a_id, user_b_id, model_version)
    WHERE user_a_id IS NOT NULL AND user_b_id IS NOT NULL;

CREATE INDEX IF NOT EXISTS idx_collusion_findings_user_a
    ON collusion_findings (user_a_id) WHERE user_a_id IS NOT NULL;

CREATE INDEX IF NOT EXISTS idx_collusion_findings_user_b
    ON collusion_findings (user_b_id) WHERE user_b_id IS NOT NULL;
