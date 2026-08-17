-- Records why a withdrawal did not auto-approve.
--
-- The detector wakes on a schedule, so between a suspicious game and a case
-- being opened there is a window in which the winnings can simply be withdrawn.
-- A hold closes it: the request stops approving itself and waits for a human.
--
-- It is not a rejection and not a frozen balance — the funds are reserved
-- exactly as they always are. The column exists so nobody approves a payout past
-- a fair-play review without being told one was running.
--
-- Guarded because on a fresh database Hibernate creates the table after Flyway
-- has run, already with this column.
DO $$
BEGIN
    IF to_regclass('public.crypto_withdrawals') IS NOT NULL THEN
        ALTER TABLE crypto_withdrawals ADD COLUMN IF NOT EXISTS hold_reason VARCHAR(255);
    END IF;
END $$;
