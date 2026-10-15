-- The dark contract of the withdrawal + KYC batch (EG-586): the schema learns
-- what the next slices will write, while nothing writes it yet.
--
-- A withdrawal can now be called back by its owner (CANCELLED) or filed past
-- the no-verification allowance and wait for an identity check (AWAITING_KYC),
-- and the row remembers when each step of its life happened. This release
-- produces none of it. That is the point: a rollback target that already knows
-- every column and status can read every row the later releases write.
--
-- 1. crypto_withdrawals gains approved_at, completed_at, cancelled_at,
--    review_started_at, queued_at and kyc_released_at, all TIMESTAMP like
--    submitted_at (V37). The entity declares them too; Flyway runs before
--    ddl-auto, so the migration adds them rather than leaving it to Hibernate.
-- 2. The status CHECK is recreated with the two new values. V37 declared it
--    inline, so Postgres named it crypto_withdrawals_status_check.
-- 3. One request per account may wait for KYC: a partial unique index. A
--    partial index cannot be declared on the entity, so this file is the only
--    place it exists.
-- 4. Backfill of what the old rows already know: a completed row is never
--    updated afterwards, so its updated_at is when it completed; a request
--    still queued has waited since it was created.
-- 5. kyc_documents.file_name: the name of the photograph as the uploader sent it.
--
-- Guarded and idempotent; every block can be run on its own.

DO $$
BEGIN
    IF to_regclass('public.crypto_withdrawals') IS NULL THEN
        RETURN;
    END IF;

    ALTER TABLE crypto_withdrawals ADD COLUMN IF NOT EXISTS approved_at TIMESTAMP;
    ALTER TABLE crypto_withdrawals ADD COLUMN IF NOT EXISTS completed_at TIMESTAMP;
    ALTER TABLE crypto_withdrawals ADD COLUMN IF NOT EXISTS cancelled_at TIMESTAMP;
    ALTER TABLE crypto_withdrawals ADD COLUMN IF NOT EXISTS review_started_at TIMESTAMP;
    ALTER TABLE crypto_withdrawals ADD COLUMN IF NOT EXISTS queued_at TIMESTAMP;
    ALTER TABLE crypto_withdrawals ADD COLUMN IF NOT EXISTS kyc_released_at TIMESTAMP;

    ALTER TABLE crypto_withdrawals DROP CONSTRAINT IF EXISTS crypto_withdrawals_status_check;

    ALTER TABLE crypto_withdrawals ADD CONSTRAINT crypto_withdrawals_status_check
        CHECK (status IN (
            'REQUESTED',
            'APPROVED',
            'PROCESSING',
            'COMPLETED',
            'REJECTED',
            'FAILED',
            'CANCELLED',
            'AWAITING_KYC'
        ));

    CREATE UNIQUE INDEX IF NOT EXISTS uq_crypto_withdrawals_awaiting_kyc
        ON crypto_withdrawals (user_id) WHERE status = 'AWAITING_KYC';

    UPDATE crypto_withdrawals SET completed_at = updated_at
        WHERE status = 'COMPLETED' AND completed_at IS NULL;

    UPDATE crypto_withdrawals SET queued_at = created_at
        WHERE status = 'REQUESTED' AND queued_at IS NULL;
END $$;

DO $$
BEGIN
    IF to_regclass('public.kyc_documents') IS NULL THEN
        RETURN;
    END IF;

    ALTER TABLE kyc_documents ADD COLUMN IF NOT EXISTS file_name VARCHAR(255);
END $$;
