-- The receipt for one brand's contribution to one event.
--
-- Four money columns rather than one net figure, for the reason V85 gives about
-- fairplay_refunds: promised, paid and refunded mean different things and a
-- brand reconciles against all three. boost_promised always equals
-- boost_paid + boost_refunded, and the CHECK says so — a receipt that does not
-- balance is a bug, not a rounding artifact.
--
-- UNIQUE (tournament_id) is the double-count guard. The listener that writes
-- these consumes a re-publishing event, and a second receipt would double every
-- figure on the dashboard.
--
-- tournament_id and funder_user_id are plain scalars with no foreign key: the
-- receipt must outlive both, and `sponsor` reads tournaments through a query
-- service rather than by navigation.

CREATE TABLE IF NOT EXISTS sponsor_settlements (
    id             BIGSERIAL      PRIMARY KEY,
    sponsor_id     BIGINT         NOT NULL REFERENCES sponsors(id),
    campaign_id    BIGINT         REFERENCES sponsor_campaigns(id),
    tournament_id  VARCHAR(16)    NOT NULL,
    funder_user_id BIGINT         NOT NULL,
    boost_promised NUMERIC(19, 2) NOT NULL DEFAULT 0 CHECK (boost_promised >= 0),
    boost_paid     NUMERIC(19, 2) NOT NULL DEFAULT 0 CHECK (boost_paid     >= 0),
    boost_refunded NUMERIC(19, 2) NOT NULL DEFAULT 0 CHECK (boost_refunded >= 0),
    fee_amount     NUMERIC(19, 2) NOT NULL DEFAULT 0 CHECK (fee_amount     >= 0),
    paid_at        TIMESTAMP      NOT NULL,
    created_at     TIMESTAMP,
    updated_at     TIMESTAMP,

    CONSTRAINT uq_sponsor_settlements_tournament UNIQUE (tournament_id),
    CONSTRAINT ck_sponsor_settlements_balances
        CHECK (boost_paid + boost_refunded = boost_promised)
);

CREATE INDEX IF NOT EXISTS idx_sponsor_settlements_sponsor
    ON sponsor_settlements (sponsor_id, paid_at);
