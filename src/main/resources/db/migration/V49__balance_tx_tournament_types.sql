-- Widen the balance_transactions.type CHECK for TOURNAMENT_WIN and
-- TOURNAMENT_LOSS.
--
-- Hibernate does not widen an existing CHECK when an enum gains a value
-- (ddl-auto=update only adds), so without this every tournament settlement
-- fails with a check-constraint violation and the prize is silently never
-- written. Same shape as V46, which had to do this for the puzzle types, and
-- V38 before it for REFERRAL_BONUS.
--
-- Escrow deliberately reuses GAME_RESERVE / GAME_RESERVE_RELEASE rather than
-- adding tournament-specific hold types: those two mean "hold" and "release",
-- and reference_type ('Tournament') already says what the hold is for. Note
-- that both the organizer's prize-fund deposit and every player's entry fee are
-- held under that one reference, which is why MoneyService needed a per-user
-- release — the whole-reference form would refund the entire field when one
-- player withdraws.
--
-- Recreated with the full current value set; idempotent.

ALTER TABLE balance_transactions DROP CONSTRAINT IF EXISTS balance_transactions_type_check;

ALTER TABLE balance_transactions ADD CONSTRAINT balance_transactions_type_check
    CHECK (type IN (
        'CRYPTO_DEPOSIT', 'CRYPTO_WITHDRAWAL', 'FIAT_DEPOSIT', 'FIAT_WITHDRAWAL',
        'GAME_RESERVE', 'GAME_RESERVE_RELEASE', 'GAME_WIN', 'GAME_LOSS',
        'PUZZLE_WIN', 'PUZZLE_LOSS',
        'TOURNAMENT_WIN', 'TOURNAMENT_LOSS',
        'COMMISSION', 'REFERRAL_BONUS', 'ADJUSTMENT'));
