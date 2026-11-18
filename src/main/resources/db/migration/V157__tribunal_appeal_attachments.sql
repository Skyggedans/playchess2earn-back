-- Files an appellant attaches to their appeal (EG-783): screenshots, a PDF, a
-- plain-text PGN or study. V82 shipped appeals as text only because nothing
-- stood behind an upload; the private bucket KYC documents use now does, so the evidence the mockup's dropzone promised has somewhere to go.
--
-- One row per stored object. The object itself lives in the private bucket
-- under object_key, which never leaves the server: the appellant reads back
-- the name, type and size, and an admin reaches the bytes only through a
-- short-lived signed link minted per file.
--
-- The FK cascades because an attachment is part of its appeal and means
-- nothing without it. Tribunal cases are never deleted today -- there is no
-- retention rule for them -- so this is the rule for the day one is, not a
-- sweep that runs now.
--
-- A new table the entity AppealAttachment maps; ddl-auto alone would leave it
-- to Hibernate, which FreshDatabaseMigrationTest refuses. The id is IDENTITY,
-- so no sequence is needed.
CREATE TABLE IF NOT EXISTS tribunal_appeal_attachments (
    id             BIGSERIAL PRIMARY KEY,
    appeal_case_id BIGINT       NOT NULL REFERENCES tribunal_cases (id) ON DELETE CASCADE,
    object_key     VARCHAR(255) NOT NULL,
    file_name      VARCHAR(120),
    content_type   VARCHAR(64)  NOT NULL,
    size_bytes     BIGINT       NOT NULL,
    created_at     TIMESTAMP,
    updated_at     TIMESTAMP
);

-- Every read is "the attachments of this appeal", oldest first.
CREATE INDEX IF NOT EXISTS idx_tribunal_appeal_attachments_appeal
    ON tribunal_appeal_attachments (appeal_case_id, id);
