-- EG-513: "the newest" row is read by created_at, never by id: each replica
-- hands out ids from a block of its own, so a row written later can carry the
-- lower id. That needs created_at to be there.
--
-- Until EG-513 an update could null it: an entity saved as a rebuilt copy
-- that did not carry created_at had the merge write NULL over it (the EG-499
-- class). A KYC attempt lost it when it was submitted and when it was decided,
-- a withdrawal code when it was spent or guessed at. The column is no longer
-- written by an update through an entity; the rows already nulled are dated
-- here from what they kept:
--   - an attempt by its submission (then its decision, its last write) — later
--     than it was begun, but a player's attempts follow one another, one open
--     at a time, so their order holds;
--   - a code by its last write (then its expiry) — no earlier than it was
--     sent, so the throttles and the retention sweep count it a little late,
--     never early.
--
-- The newest attempt of an account is read with (user_id, created_at): the
-- standing of every account with neither an approval nor an open attempt,
-- which without it reads the whole table, as the id order did before it.
--
-- Guarded: on a fresh database neither table exists yet when this runs.
DO $$
BEGIN
    IF to_regclass('public.kyc_verifications') IS NOT NULL THEN
        UPDATE kyc_verifications
           SET created_at = coalesce(submitted_at, decided_at, updated_at)
         WHERE created_at IS NULL;

        CREATE INDEX IF NOT EXISTS idx_kyc_verifications_user
            ON kyc_verifications (user_id, created_at);
    END IF;

    IF to_regclass('public.crypto_withdrawal_confirmations') IS NOT NULL THEN
        UPDATE crypto_withdrawal_confirmations
           SET created_at = coalesce(updated_at, expires_at)
         WHERE created_at IS NULL;
    END IF;
END $$;
