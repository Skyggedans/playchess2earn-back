-- Sponsor missions: what a brand buys beyond a prize boost, and what a player
-- can earn from it.
--
-- WHY THE CATALOG IS NOT A TABLE
--
-- `sponsor_missions.template` is a CHECK'd enum, not a foreign key to a table a
-- brand can write. The design's board 3 names three missions that must never
-- exist — "win with the Scandinavian Defence", "win two in a row", "finish top
-- ten" — each of which pays for what happens on the board and turns a sponsor's
-- budget into pressure on rated play. A table of sponsor-authored missions
-- would make those expressible with a UI check as the only guard. A closed
-- enum makes them unexpressible, and widening it is a migration with this
-- comment attached.
--
-- WHY THE MONEY IS THREE COLUMNS
--
-- paid / committed / refunded, against total_budget. `committed` is the reward
-- promised to somebody who finished the mission but has not collected it yet,
-- and it moves at the moment a claim becomes claimable rather than at payment.
-- Without it, two hundred players hit the bar on a budget of a hundred payouts
-- and a hundred of them are shown a Claim button that will fail. Same argument
-- V89 makes for a campaign's four columns, one level down.
--
-- WHY `period` EXISTS
--
-- UNIQUE (mission_id, user_id, period) carries both caps in one constraint: the
-- calendar day for a per-day mission, and the sentinel 1970-01-01 for one that
-- pays a player once ever. A nullable column would not work — Postgres treats
-- nulls as distinct in a unique index, so "once" would become "any number of
-- times". This constraint IS the idempotency mechanism; the service is not
-- trusted with it.
--
-- ENUM CHECKS
--
-- Taken deliberately, for the reason V89 gives: a typo'd `integrity` would
-- legalise a mission that changes how people play, and a typo'd `reward_type`
-- would pay cash for a badge. Adding a value to any of them REQUIRES a
-- follow-up DROP + re-ADD migration.
--
-- Guarded and idempotent throughout. Hibernate creates the same tables
-- afterwards and finds them already there.

ALTER TABLE sponsor_campaigns
    ADD COLUMN IF NOT EXISTS mission_budget     NUMERIC(19, 2) NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS committed_missions NUMERIC(19, 2) NOT NULL DEFAULT 0;

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint WHERE conname = 'ck_sponsor_campaigns_missions'
    ) THEN
        -- The mirror of ck_sponsor_campaigns_committed, one budget over: a
        -- campaign may not promise missions more than it set aside for them.
        ALTER TABLE sponsor_campaigns
            ADD CONSTRAINT ck_sponsor_campaigns_missions
            CHECK (committed_missions <= mission_budget);
    END IF;
END $$;

CREATE TABLE IF NOT EXISTS sponsor_missions (
    id                    BIGSERIAL      PRIMARY KEY,
    campaign_id           BIGINT         NOT NULL REFERENCES sponsor_campaigns(id),
    -- Null means the mission spans the campaign rather than one event. No FK:
    -- the module edge points one way and `sponsor` does not walk into
    -- tournament state from a read path.
    tournament_id         VARCHAR(16),
    template              VARCHAR(255)   NOT NULL
        CHECK (template IN ('FINISH_EVENT', 'PLAY_GAMES', 'SOLVE_PUZZLE',
                            'PUZZLE_STREAK', 'BRING_A_FRIEND')),
    status                VARCHAR(255)   NOT NULL
        CHECK (status IN ('DRAFT', 'ACTIVE', 'EXHAUSTED', 'ENDED', 'REFUNDED')),
    reward_type           VARCHAR(255)   NOT NULL
        CHECK (reward_type IN ('CASH', 'RAFFLE', 'PROMO_CODE', 'BADGE')),
    reward_amount         NUMERIC(19, 2) NOT NULL DEFAULT 0 CHECK (reward_amount >= 0),
    threshold             INTEGER        NOT NULL DEFAULT 1 CHECK (threshold >= 1),
    cap_per_player        INTEGER        NOT NULL DEFAULT 1 CHECK (cap_per_player >= 1),
    cap_per_day           INTEGER        CHECK (cap_per_day IS NULL OR cap_per_day >= 1),
    total_budget          NUMERIC(19, 2) NOT NULL DEFAULT 0 CHECK (total_budget >= 0),
    paid                  NUMERIC(19, 2) NOT NULL DEFAULT 0 CHECK (paid      >= 0),
    committed             NUMERIC(19, 2) NOT NULL DEFAULT 0 CHECK (committed >= 0),
    refunded              NUMERIC(19, 2) NOT NULL DEFAULT 0 CHECK (refunded  >= 0),
    min_reputation        INTEGER        NOT NULL DEFAULT 0,
    min_account_age_days  INTEGER        NOT NULL DEFAULT 0,
    requires_joined_event BOOLEAN        NOT NULL DEFAULT FALSE,
    expires_at            TIMESTAMP,
    created_at            TIMESTAMP,
    updated_at            TIMESTAMP,

    -- Escrow covers what a mission has handed out and what it has given back.
    -- The database half of "no mission pays money it was not funded for".
    CONSTRAINT ck_sponsor_missions_spend
        CHECK (paid + refunded <= total_budget)
);

CREATE INDEX IF NOT EXISTS idx_sponsor_missions_campaign
    ON sponsor_missions (campaign_id, id);

CREATE INDEX IF NOT EXISTS idx_sponsor_missions_tournament
    ON sponsor_missions (tournament_id);

CREATE TABLE IF NOT EXISTS sponsor_mission_claims (
    id                   BIGSERIAL      PRIMARY KEY,
    mission_id           BIGINT         NOT NULL REFERENCES sponsor_missions(id),
    user_id              BIGINT         NOT NULL REFERENCES users(id),
    period               DATE           NOT NULL,
    state                VARCHAR(255)   NOT NULL
        CHECK (state IN ('ACTIVE', 'CLAIMABLE', 'PAID', 'EXPIRED')),
    progress             INTEGER        NOT NULL DEFAULT 0 CHECK (progress >= 0),
    amount               NUMERIC(19, 2) NOT NULL DEFAULT 0 CHECK (amount >= 0),
    became_claimable_at  TIMESTAMP,
    paid_at              TIMESTAMP,
    expired_at           TIMESTAMP,
    created_at           TIMESTAMP,
    updated_at           TIMESTAMP,

    -- The idempotency mechanism. See the header.
    CONSTRAINT uq_sponsor_mission_claims_player_period
        UNIQUE (mission_id, user_id, period),

    -- A paid claim promised something. Catches a payment booked against a row
    -- that never became claimable.
    CONSTRAINT ck_sponsor_mission_claims_paid
        CHECK (state <> 'PAID' OR (amount > 0 AND paid_at IS NOT NULL))
);

CREATE INDEX IF NOT EXISTS idx_sponsor_mission_claims_user
    ON sponsor_mission_claims (user_id, state);
