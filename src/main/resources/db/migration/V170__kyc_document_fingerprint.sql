-- One verified person, one account (EG-844).
--
-- An approval now keeps the approved document's keyed fingerprint (HMAC-SHA256
-- of country, type and normalised number; the key is a deployment secret), and
-- never the number. One document may stand behind one approval. A submission
-- whose document another account was verified with is held as
-- DUPLICATE_SUSPECTED for a person to decide: open, so the account can neither
-- submit again nor read as verified, and undecided, so decided_at stays null.

DO $$
BEGIN
    IF to_regclass('public.kyc_verifications') IS NULL THEN
        RETURN;
    END IF;

    ALTER TABLE kyc_verifications ADD COLUMN IF NOT EXISTS document_fingerprint VARCHAR(64);

    ALTER TABLE kyc_verifications DROP CONSTRAINT IF EXISTS kyc_verifications_status_check;

    ALTER TABLE kyc_verifications ADD CONSTRAINT kyc_verifications_status_check
        CHECK (status IN ('DRAFT', 'PENDING', 'APPROVED', 'REJECTED', 'DUPLICATE_SUSPECTED'));

    -- The open attempt now includes a held duplicate.
    DROP INDEX IF EXISTS uq_kyc_verifications_open;

    CREATE UNIQUE INDEX uq_kyc_verifications_open
        ON kyc_verifications (user_id) WHERE status IN ('DRAFT', 'PENDING', 'DUPLICATE_SUSPECTED');

    CREATE UNIQUE INDEX IF NOT EXISTS uq_kyc_verifications_document
        ON kyc_verifications (document_fingerprint) WHERE status = 'APPROVED';
END
$$;
