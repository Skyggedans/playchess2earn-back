-- Marks a lobby game as having been created by the arena pairer.
--
-- A plain id and not a foreign key on purpose: the `tournament` module depends
-- on `lobby` (it asks lobby to create the pairing's game), so a constraint
-- pointing the other way would be the database asserting a module edge that
-- must not exist. The tournament side owns the authoritative link in
-- `tournament_pairings.game_id`; this column exists so `game` can answer "was
-- this a tournament game?" without a join across the boundary — which is what
-- decides whether it is rated despite carrying no stake.
--
-- lobby.type gains 'TOURNAMENT' at the same time; that column carries no CHECK
-- constraint, so the enum value needs no migration of its own.
--
-- Also added by Hibernate (ddl-auto=update); guarded + idempotent.

ALTER TABLE lobby ADD COLUMN IF NOT EXISTS tournament_id VARCHAR(16);

CREATE INDEX IF NOT EXISTS idx_lobby_tournament ON lobby(tournament_id);
