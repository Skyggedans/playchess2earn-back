-- The two things a would-be moderator must actually do: sit a calibration test,
-- and post a refundable bond.
--
-- WHY THE PAPER IS SNAPSHOTTED, NOT LOOKED UP
--
-- `tribunal_calibration_answers.expected` records the verdict AS IT STOOD when
-- the question was drawn. An appeal can overturn a case between a candidate
-- being asked about it and answering, and marking somebody wrong for the answer
-- that was right when they were asked is exactly the error the reviewer-accuracy
-- scoring already refuses to make (it excludes timed-out cases for the same
-- reason). Reading the verdict back off `tribunal_cases` at scoring time would
-- reintroduce it.
--
-- WHY questions_asked AND pass_mark ARE COLUMNS
--
-- Both are configuration, and both are stamped onto the row at start —
-- `TribunalCase.closes_at`'s argument. Changing `tribunal.moderator.*` must not
-- move the bar under a sitting already in flight, and a test scored against a
-- pass mark it was never told about is not the test that was taken.
--
-- WHY THE BOND HAS NO AMOUNT ON THE BALANCE SIDE
--
-- There is no bond ledger here. The money is escrowed on the moderator's own
-- `user_balances` row under reference type 'ModeratorBond', through the same
-- reserve/release path as every other hold, so `MoneyService.totalCustodyUsd()`
-- stays the one number to reconcile against. `amount_usd` below records what
-- was asked for at the time, so changing the configured figure never rewrites
-- what somebody actually posted.
--
-- ENUM CHECKS
--
-- Written here because `ddl-auto=update` will not create them. Adding a value to
-- any of them REQUIRES a follow-up DROP + re-ADD migration (V89's note).
--
-- Guarded and idempotent throughout; Hibernate creates the same tables
-- afterwards and finds them already there. The only foreign key out of this set
-- is to `users`, which every migration since V80 already assumes.

CREATE TABLE IF NOT EXISTS tribunal_calibration_sessions (
    id              BIGSERIAL PRIMARY KEY,
    user_id         BIGINT    NOT NULL REFERENCES users(id),
    attempt         INTEGER   NOT NULL CHECK (attempt >= 1),
    started_at      TIMESTAMP NOT NULL,
    expires_at      TIMESTAMP NOT NULL,
    submitted_at    TIMESTAMP,
    score           INTEGER   CHECK (score >= 0),
    questions_asked INTEGER   NOT NULL CHECK (questions_asked > 0),
    pass_mark       INTEGER   NOT NULL CHECK (pass_mark > 0),
    passed          BOOLEAN   NOT NULL DEFAULT FALSE,
    created_at      TIMESTAMP,
    updated_at      TIMESTAMP,

    -- A pass cannot be scored above the paper that was set.
    CONSTRAINT ck_calibration_sessions_score CHECK (score IS NULL OR score <= questions_asked),
    CONSTRAINT ck_calibration_sessions_mark  CHECK (pass_mark <= questions_asked)
);

-- Reads are always "this user's latest sitting".
CREATE INDEX IF NOT EXISTS idx_calibration_sessions_user
    ON tribunal_calibration_sessions (user_id, started_at);

CREATE TABLE IF NOT EXISTS tribunal_calibration_answers (
    id         BIGSERIAL    PRIMARY KEY,
    session_id BIGINT       NOT NULL REFERENCES tribunal_calibration_sessions(id),
    -- Scalar, no FK, exactly as `tribunal_votes.case_id` is: the tribunal
    -- module addresses cases by id and keeps no object graph. It also keeps
    -- this migration runnable against a database where `tribunal_cases` is
    -- Hibernate's and not yet created (V62's argument).
    case_id    BIGINT       NOT NULL,
    position   INTEGER      NOT NULL CHECK (position >= 1),
    answer     VARCHAR(255) CHECK (answer IN ('GUILTY', 'NOT_GUILTY', 'ABSTAIN')),
    expected   VARCHAR(255) NOT NULL CHECK (expected IN ('GUILTY', 'NOT_GUILTY')),
    correct    BOOLEAN,
    created_at TIMESTAMP,
    updated_at TIMESTAMP,

    -- One paper never asks the same case twice.
    CONSTRAINT uq_calibration_answers UNIQUE (session_id, case_id)
);

CREATE INDEX IF NOT EXISTS idx_calibration_answers_session
    ON tribunal_calibration_answers (session_id, position);

CREATE TABLE IF NOT EXISTS tribunal_moderator_bonds (
    id                   BIGSERIAL      PRIMARY KEY,
    user_id              BIGINT         NOT NULL REFERENCES users(id),
    amount_usd           NUMERIC(19, 2) NOT NULL CHECK (amount_usd > 0),
    state                VARCHAR(255)   NOT NULL
        CHECK (state IN ('HELD', 'RETURNED', 'SLASHED')),
    posted_at            TIMESTAMP      NOT NULL,
    settled_at           TIMESTAMP,
    settled_accuracy_pct INTEGER        CHECK (settled_accuracy_pct BETWEEN 0 AND 100),
    created_at           TIMESTAMP,
    updated_at           TIMESTAMP,

    -- One row per account, ever. The only level at which two concurrent posts
    -- cannot both succeed.
    CONSTRAINT uq_moderator_bonds_user UNIQUE (user_id)
);
