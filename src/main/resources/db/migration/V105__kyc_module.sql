-- Identity verification: two photographs, one human decision, and a record of
-- that decision that outlives the photographs.
--
-- The split between the two tables is the retention rule made structural. A
-- verification row is evidence -- "a person verified this account on this date"
-- is the thing a regulator asks for, and it is kept. A document row is the
-- passport photograph, and it is not: the sweep nulls its object_key and stamps
-- purged_at, leaving the row to say a document was seen without still holding
-- it. Deleting the decision instead would destroy the only reason any of this
-- was collected (the SponsorConsent argument, applied to a stronger case).
--
-- Also created by Hibernate (ddl-auto=update), except the partial unique
-- indexes, which it cannot express. Guarded and idempotent. Enum CHECKs match
-- the Kotlin enums; adding a value needs a follow-up widening migration
-- (V21/V29 pattern).

CREATE TABLE IF NOT EXISTS kyc_verifications (
    id            BIGSERIAL    PRIMARY KEY,
    user_id       BIGINT       NOT NULL REFERENCES users(id),
    status        VARCHAR(255) NOT NULL
        CHECK (status IN ('DRAFT', 'PENDING', 'APPROVED', 'REJECTED')),
    submitted_at  TIMESTAMP,
    decided_at    TIMESTAMP,
    -- The admin id as a scalar, no FK, matching the repo's cross-module id style.
    reviewed_by   BIGINT,
    -- Shown to the user. There is deliberately no internal-notes column: one
    -- free-form field, one audience, so nothing a reviewer types can be written
    -- for one reader and read by another.
    decision_note VARCHAR(500),
    purged_at     TIMESTAMP,
    created_at    TIMESTAMP,
    updated_at    TIMESTAMP,
    -- A decision and its date arrive together or not at all.
    CONSTRAINT ck_kyc_verifications_decided
        CHECK ((status IN ('APPROVED', 'REJECTED')) = (decided_at IS NOT NULL))
);

-- One open attempt per account. "Which attempt is this upload for" must have
-- exactly one answer under two concurrent uploads, not only in the happy path.
CREATE UNIQUE INDEX IF NOT EXISTS uq_kyc_verifications_open
    ON kyc_verifications (user_id) WHERE status IN ('DRAFT', 'PENDING');

-- One approval per account, ever. Two would make "is this account verified"
-- ambiguous, and the withdrawal allowance stops reading history on the strength
-- of that answer.
CREATE UNIQUE INDEX IF NOT EXISTS uq_kyc_verifications_approved
    ON kyc_verifications (user_id) WHERE status = 'APPROVED';

-- The review queue, oldest first.
CREATE INDEX IF NOT EXISTS idx_kyc_verifications_status
    ON kyc_verifications (status, submitted_at);

-- The retention sweep's exact predicate. Almost no row ever qualifies, which is
-- the point: the sweep should read nothing on almost every run.
CREATE INDEX IF NOT EXISTS idx_kyc_verifications_purge
    ON kyc_verifications (decided_at)
    WHERE purged_at IS NULL AND decided_at IS NOT NULL;

CREATE TABLE IF NOT EXISTS kyc_documents (
    id               BIGSERIAL    PRIMARY KEY,
    verification_id  BIGINT       NOT NULL REFERENCES kyc_verifications(id),
    kind             VARCHAR(255) NOT NULL CHECK (kind IN ('ID_DOCUMENT', 'SELFIE')),
    status           VARCHAR(255) NOT NULL
        CHECK (status IN ('UPLOADED', 'ACCEPTED', 'REJECTED')),
    -- Nullable, and nullable on purpose: a purge clears the key and keeps the
    -- row. A null here means the file is gone, not that it never existed.
    object_key       VARCHAR(255),
    content_type     VARCHAR(255) NOT NULL,
    size_bytes       BIGINT       NOT NULL,
    rejection_reason VARCHAR(500),
    purged_at        TIMESTAMP,
    created_at       TIMESTAMP,
    updated_at       TIMESTAMP
);

-- One live document of each kind per attempt: a re-upload REPLACES rather than
-- piles up, so a reviewer never has to guess which photograph is current.
CREATE UNIQUE INDEX IF NOT EXISTS uq_kyc_documents_kind
    ON kyc_documents (verification_id, kind);
