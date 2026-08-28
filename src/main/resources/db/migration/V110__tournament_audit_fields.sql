-- Fields the tournament page needs and could not derive.
--
-- Guarded like V47: Hibernate's ddl-auto=update also creates these, so the
-- migration has to be a no-op when it has already done so.
--
-- previous_rank — where a player stood immediately before their last finished
-- game, written by TournamentResultService in the same save as the award. The
-- page shows the difference as "▲2"; without a stored position there is nothing
-- to compare against across a reload.
--
-- peak_viewers — the high-water mark of people watching this tournament's
-- boards, for the sponsor's reach panel. A running maximum, because the current
-- count answers a different question and a sponsor is buying the peak.
ALTER TABLE tournament_players ADD COLUMN IF NOT EXISTS previous_rank INT;
ALTER TABLE tournaments ADD COLUMN IF NOT EXISTS peak_viewers INT NOT NULL DEFAULT 0;
