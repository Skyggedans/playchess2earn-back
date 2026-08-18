-- The withdrawal fee stops being charged on top and starts being taken out of
-- the amount. `amount` is now what leaves the balance, `net_amount` is what the
-- chain actually carries, and `total_charge_usd` equals `amount_usd`.
--
-- Rows written before this ran mean the opposite: their `amount` was broadcast
-- unreduced and `total_charge_usd` was amount + fee. Both meanings have to
-- coexist in this table forever -- a completed payout is history and must never
-- be re-read under rules that did not exist when it was made -- so every row
-- records which one it was written under, and `net_amount` is backfilled from
-- the old meaning.
--
-- That backfill is also what keeps a REQUESTED or APPROVED row, filed before
-- the deploy and broadcast after it, paid exactly what its owner was quoted
-- instead of a fee short. It is the reason the sender reads a stored net rather
-- than recomputing amount - fee.
--
-- Also created by Hibernate (ddl-auto=update), which would add the columns but
-- neither backfill them, nor make them NOT NULL on a populated table, nor add
-- the CHECKs. Guarded and idempotent, like the rest.
DO $$
BEGIN
    IF to_regclass('public.crypto_withdrawals') IS NOT NULL THEN
        ALTER TABLE crypto_withdrawals ADD COLUMN IF NOT EXISTS net_amount NUMERIC(36, 18);
        ALTER TABLE crypto_withdrawals ADD COLUMN IF NOT EXISTS fee_mode   VARCHAR(255);

        UPDATE crypto_withdrawals SET net_amount = amount   WHERE net_amount IS NULL;
        UPDATE crypto_withdrawals SET fee_mode   = 'ADDED'  WHERE fee_mode   IS NULL;

        ALTER TABLE crypto_withdrawals ALTER COLUMN net_amount SET NOT NULL;
        ALTER TABLE crypto_withdrawals ALTER COLUMN fee_mode   SET NOT NULL;

        ALTER TABLE crypto_withdrawals DROP CONSTRAINT IF EXISTS crypto_withdrawals_fee_mode_check;
        ALTER TABLE crypto_withdrawals ADD CONSTRAINT crypto_withdrawals_fee_mode_check
            CHECK (fee_mode IN ('ADDED', 'DEDUCTED'));

        -- A net above the gross is money leaving on nobody's authority; a
        -- negative one is a transaction that cannot be signed.
        ALTER TABLE crypto_withdrawals DROP CONSTRAINT IF EXISTS crypto_withdrawals_net_amount_check;
        ALTER TABLE crypto_withdrawals ADD CONSTRAINT crypto_withdrawals_net_amount_check
            CHECK (net_amount >= 0 AND net_amount <= amount);
    END IF;
END $$;
