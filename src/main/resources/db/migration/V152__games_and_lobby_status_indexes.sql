-- The lobby and the live games are found by status (EG-715). The lobby list
-- (WAIT), the live feed and its count, the stale-game sweep and the seat
-- checks all filter on it, and neither table is ever pruned, so without these
-- every one of those reads scans the whole history. Plain, not partial: the
-- reads pass their statuses as parameters, which a partial predicate cannot
-- always be proven against. Guarded + idempotent, like the rest.
CREATE INDEX IF NOT EXISTS idx_games_status ON games (status);
CREATE INDEX IF NOT EXISTS idx_lobby_status ON lobby (status);
