-- What a guilty Tribunal verdict paid back to the player on the other side of
-- the board: the receipt for the clawback and the refund it produced.
--
-- Lives in the `money` module, and that placement is forced rather than chosen.
-- `tribunal` writes these rows; `game` reads them, to render the fair-play card
-- in a player's game history. A `game -> tribunal` dependency would be a module
-- cycle and would fail ModularityTests; `game -> money` and `tribunal -> money`
-- both already exist. It is also, genuinely, a ledger artifact.
--
-- The amounts are broken out instead of reduced to one figure because they mean
-- different things and the player-facing copy names them separately: the stake
-- the victim lost, the service fee the platform took on a game it should never
-- have settled, what could still be recovered from the cheat weeks later, and
-- the remainder the platform covers so the victim is made whole regardless.
--
-- case_id and offender_user_id are scalars with no FK -- the same doctrine as
-- reputation_events.case_id (V27) and account_locks.case_id (V32): they point
-- across a module boundary this table must not create an entity edge over.
-- victim_user_id DOES carry an FK; `users` is shared and already referenced from
-- everywhere.
--
-- No @Enumerated column, so there is NO CHECK constraint to widen later
-- (cf. V86, which exists because balance_transactions.type has one).
--
-- Also created by Hibernate (ddl-auto=update); guarded + idempotent, as V33.

CREATE TABLE IF NOT EXISTS fairplay_refunds (
    id                      BIGSERIAL PRIMARY KEY,
    case_id                 BIGINT         NOT NULL,   -- tribunal case; scalar, no FK -> no module cycle
    game_id                 VARCHAR(255)   NOT NULL,
    victim_user_id          BIGINT         NOT NULL REFERENCES users(id),
    offender_user_id        BIGINT         NOT NULL,   -- scalar, no FK: symmetry with case_id
    stake_amount            NUMERIC(19, 2) NOT NULL,
    fee_amount              NUMERIC(19, 2) NOT NULL,
    refunded_amount         NUMERIC(19, 2) NOT NULL,
    clawed_back_amount      NUMERIC(19, 2) NOT NULL,
    platform_covered_amount NUMERIC(19, 2) NOT NULL,
    rating_restored         INTEGER,                   -- NULL = nothing to work from (casual game, or no history row)
    paid_at                 TIMESTAMP      NOT NULL,
    created_at              TIMESTAMP,
    updated_at              TIMESTAMP
);

-- The idempotency guarantee. A verdict must never pay out twice, and two
-- concurrent resolutions of the same case would BOTH pass a service-level
-- existsBy check -- so it is enforced here, where one of them loses the insert.
CREATE UNIQUE INDEX IF NOT EXISTS uq_fairplay_refunds_case
    ON fairplay_refunds(case_id);

-- "Did I get a refund on any of these games" -- one batched lookup per page of
-- game history, never per row.
CREATE INDEX IF NOT EXISTS idx_fairplay_refunds_victim
    ON fairplay_refunds(victim_user_id);

CREATE INDEX IF NOT EXISTS idx_fairplay_refunds_game
    ON fairplay_refunds(game_id);
