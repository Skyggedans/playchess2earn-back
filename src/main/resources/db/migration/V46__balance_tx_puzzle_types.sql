-- Widen the balance_transactions.type CHECK for the new PUZZLE_WIN and
-- PUZZLE_LOSS values.
--
-- Hibernate does not widen an existing CHECK when an enum gains a value
-- (ddl-auto=update only adds), so without this every puzzle settlement fails
-- with a check-constraint violation and the payout is silently never written.
-- Same shape as V38, which had to do this for REFERRAL_BONUS.
--
-- Escrow deliberately reuses GAME_RESERVE / GAME_RESERVE_RELEASE rather than
-- adding puzzle-specific hold types: those two mean "hold" and "release", and
-- reference_type already says what the hold is for. That keeps this widening to
-- the two rows that genuinely describe a different movement.
--
-- Recreated with the full current value set; idempotent.

ALTER TABLE balance_transactions DROP CONSTRAINT IF EXISTS balance_transactions_type_check;

ALTER TABLE balance_transactions ADD CONSTRAINT balance_transactions_type_check
    CHECK (type IN (
        'CRYPTO_DEPOSIT', 'CRYPTO_WITHDRAWAL', 'FIAT_DEPOSIT', 'FIAT_WITHDRAWAL',
        'GAME_RESERVE', 'GAME_RESERVE_RELEASE', 'GAME_WIN', 'GAME_LOSS',
        'PUZZLE_WIN', 'PUZZLE_LOSS',
        'COMMISSION', 'REFERRAL_BONUS', 'ADJUSTMENT'));
