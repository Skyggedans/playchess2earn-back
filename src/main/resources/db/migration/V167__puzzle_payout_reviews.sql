-- Paid puzzle winnings are credited only after a fair-play review (EG-824).
--
-- Settlement no longer credits a winner's winnings: it returns their stake
-- (no ledger row, the escrow simply released) and writes a puzzle_payout_reviews
-- row for what they won over it, with the fair-play reading the seat was scored
-- at (EG-818). The automatic check credits a row under both thresholds as a
-- PUZZLE_WIN; an admin decides the rest. Refused, the winnings never land, the
-- stake is clawed back as FAIRPLAY_CLAWBACK and, where the mode has a pot, the
-- two go to the other players as FAIRPLAY_REFUND; a Tribunal case is opened.
-- Until then the winnings are on no balance at all: neither withdrawable nor
-- stakeable, and no wallet row.
--
-- One row per seat. decided_by is the admin's user id, null for the automatic
-- check. puzzle_session_players.payout_status mirrors where the seat stands
-- for the result card; every seat settled before this reads NONE.
CREATE TABLE IF NOT EXISTS puzzle_payout_reviews (
    id            bigserial      NOT NULL,
    session_id    varchar(16)    NOT NULL,
    player_id     bigint         NOT NULL,
    user_id       bigint         NOT NULL,
    amount        numeric(19, 2) NOT NULL,
    risk_score    integer,
    reasons       varchar(255)   NOT NULL,
    status        varchar(16)    NOT NULL,
    decided_by    bigint,
    decided_at    timestamp(6),
    refuse_reason varchar(500),
    case_id       bigint,
    created_at    timestamp(6),
    updated_at    timestamp(6),
    CONSTRAINT puzzle_payout_reviews_pkey PRIMARY KEY (id),
    CONSTRAINT uq_puzzle_payout_reviews_player UNIQUE (player_id),
    CONSTRAINT puzzle_payout_reviews_status_check CHECK (status IN ('NONE', 'UNDER_REVIEW', 'CREDITED', 'REFUSED'))
);

CREATE INDEX IF NOT EXISTS idx_puzzle_payout_reviews_status ON puzzle_payout_reviews (status, created_at);

DO $$
BEGIN
    IF to_regclass('public.puzzle_session_players') IS NULL THEN
        RETURN;
    END IF;

    ALTER TABLE puzzle_session_players ADD COLUMN IF NOT EXISTS payout_status VARCHAR(16) NOT NULL DEFAULT 'NONE';
END $$;
