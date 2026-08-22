-- When a timed payout hold stops applying.
--
-- PayoutHoldPort used to answer one question -- "is this account under review" --
-- and the only answer it could give was "yes, until a human says otherwise". The
-- reputation band needs a different shape: the profile's perks table promises a
-- warned account that "withdrawals are held 48 h", which is a TERM, not a queue.
-- Without a deadline on the row there is nothing to distinguish the two, and a
-- request would sit in REQUESTED until an admin happened to look at it -- which
-- is precisely the promise the copy does not make.
--
-- NULL on every other row, including one held for a fair-play review: those end
-- when the question behind them is answered, and putting a clock on a live review
-- would release the money mid-review.
--
-- Partial index, because the sweeper's predicate is exactly "REQUESTED and has a
-- deadline" and essentially no row qualifies.
--
-- Also created by Hibernate (ddl-auto=update); guarded + idempotent.
DO $$
BEGIN
    IF to_regclass('public.crypto_withdrawals') IS NOT NULL THEN
        ALTER TABLE crypto_withdrawals ADD COLUMN IF NOT EXISTS auto_approve_after TIMESTAMP;

        CREATE INDEX IF NOT EXISTS idx_crypto_withdrawals_auto_approve
            ON crypto_withdrawals (auto_approve_after)
            WHERE status = 'REQUESTED' AND auto_approve_after IS NOT NULL;
    END IF;
END $$;
