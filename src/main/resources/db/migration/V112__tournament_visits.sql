-- Distinct visitors to a tournament page, per day.
--
-- Modelled on `sponsor_visits` (V93) down to the shape of the key: a salted
-- hash of IP + User-Agent, unique per (tournament, visitor, day), so a refresh
-- is not a second view and no identity is stored. The sponsor's reach panel
-- asks for "page views today" and nothing was counting them; the play and
-- spectate numbers beside it were exact, and this one had to be at least
-- honest about being a visitor count rather than an impression count.
--
-- No FK on tournament_id, for the same reason sponsor_visits has none on
-- sponsor_id: an analytics row must never be able to block a delete.
CREATE TABLE IF NOT EXISTS tournament_visits (
    id            BIGSERIAL PRIMARY KEY,
    tournament_id VARCHAR(64) NOT NULL,
    visitor_key   VARCHAR(64) NOT NULL,
    day           DATE        NOT NULL,
    created_at    TIMESTAMP,
    updated_at    TIMESTAMP,
    CONSTRAINT uq_tournament_visits UNIQUE (tournament_id, visitor_key, day)
);

CREATE INDEX IF NOT EXISTS idx_tournament_visits_day
    ON tournament_visits (tournament_id, day);
