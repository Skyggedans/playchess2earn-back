-- Narrows crypto_auto_withdrawals.threshold_usd to numeric(18,2), matching the
-- spec and the ledger's own precision.
--
-- It shipped as numeric(18,4), which let a sub-cent threshold (e.g. 5.0050,
-- reachable from a plain money input) reach reserveForWithdrawal as an excess
-- of 94.9950. available_amount and pending_amount are numeric(19,2) and round
-- independently: available lands on 5.01, pending on 95.00, and the two now
-- sum to 100.01 — a cent minted on every trigger that totalCustodyUsd() never
-- sees leave.
--
-- Existing rows are rounded rather than truncated, so a user who already set
-- a sub-cent value keeps the amount closest to what they asked for instead of
-- losing it outright. New saves are validated at the service boundary
-- (CryptoAutoWithdrawalService.save) and refused before they ever reach here;
-- this only matters for rows written before that guard existed.
--
-- Also matches Hibernate (ddl-auto=update), which now declares the column at
-- scale 2 too. Guarded because on a fresh database Hibernate creates the
-- table, at the narrow scale already, after Flyway has run.
DO $$
BEGIN
    IF to_regclass('public.crypto_auto_withdrawals') IS NOT NULL THEN
        ALTER TABLE crypto_auto_withdrawals
            ALTER COLUMN threshold_usd TYPE NUMERIC(18, 2) USING ROUND(threshold_usd, 2);
    END IF;
END $$;
