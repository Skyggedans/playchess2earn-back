-- Marks a withdrawal as filed by a standing auto-withdrawal instruction
-- rather than typed by the user.
--
-- It is the whole reason CryptoWithdrawalService.reject() and
-- CryptoWithdrawalProcessor.fail() can tell which instruction to pause: a
-- filed withdrawal's reserve (available -> pending) is the scheduler's entire
-- idempotency mechanism — the next tick reads a lower balance and files
-- nothing — but both terminal non-COMPLETED outcomes give the reserve back.
-- Without this column, neither path can tell an auto-filed request from a
-- manual one, and the identical excess re-files against the identical
-- destination on every following tick, forever.
--
-- Also created by Hibernate (ddl-auto=update). Guarded and idempotent.
DO $$
BEGIN
    IF to_regclass('public.crypto_withdrawals') IS NOT NULL THEN
        ALTER TABLE crypto_withdrawals
            ADD COLUMN IF NOT EXISTS filed_by_auto_withdrawal BOOLEAN NOT NULL DEFAULT false;
    END IF;
END $$;
