-- The Audience and Brand halves of the mission catalog: watching, a quiz, and
-- consent to be marketed to.
--
-- One migration rather than three, because all three widen the same
-- `sponsor_missions.template` CHECK and splitting that across files would mean
-- three DROP + re-ADD passes over one constraint for no gain.
--
-- WHAT IS NOT HERE: WATCH_MINUTES
--
-- Watching needs no table. Minutes accrue in Redis, sampled by a tick, and
-- reach a mission as an ordinary MissionSignal — the claim row that results is
-- the same one every other template writes. Nothing durable is stored about who
-- watched what, which is the correct amount for a counter that pays small
-- change.
--
-- WHY A QUIZ HAS A REVIEW STATE
--
-- It is the only sponsor-authored copy a player ever sees. Everything else a
-- brand buys is a number. `sponsor_quizzes.status` is the gate, and
-- `ck_sponsor_quizzes_reviewed` makes the record of who read it as durable as
-- the permission itself.
--
-- WHY correct_index LIVES HERE AND NOT IN A DTO
--
-- The answer key never leaves the server. A quiz that shipped its own would be
-- a mission anybody could pass with the network tab open, and the reward is
-- real.
--
-- WHY PROMO CODES ARE A POOL
--
-- A code the platform invents means nothing at the brand's till, so these are
-- the brand's own, pasted in when the mission is created. Handing one out is
-- allocation, not creation — which is also what makes a code mission finite
-- without a money budget behind it.
-- `uq_sponsor_promo_codes_player` is the guard that matters: one player takes
-- at most one code from a mission, held by the database rather than by whoever
-- writes the next claim path.
--
-- WHY A CONSENT IS NEVER DELETED
--
-- `withdrawn_at` is set and the row stays. Deleting it would destroy the
-- evidence that consent was ever given — the thing a regulator asks for — and
-- would also lose the record that it was taken back. The wording is stored
-- verbatim rather than referenced, so a brand editing its blurb cannot
-- retroactively change what people agreed to.
--
-- Guarded and idempotent throughout.

DO $$
BEGIN
    IF to_regclass('public.sponsor_missions') IS NULL THEN
        RETURN;
    END IF;

    ALTER TABLE sponsor_missions DROP CONSTRAINT IF EXISTS sponsor_missions_template_check;

    ALTER TABLE sponsor_missions ADD CONSTRAINT sponsor_missions_template_check
        CHECK (template IN (
            'FINISH_EVENT', 'PLAY_GAMES', 'SOLVE_PUZZLE', 'PUZZLE_STREAK',
            'BRING_A_FRIEND', 'WATCH_MINUTES', 'BRAND_QUIZ', 'NEWSLETTER_OPT_IN'
        ));
END $$;

CREATE TABLE IF NOT EXISTS sponsor_quizzes (
    id                  BIGSERIAL     PRIMARY KEY,
    mission_id          BIGINT        NOT NULL UNIQUE REFERENCES sponsor_missions(id),
    title               VARCHAR(200)  NOT NULL,
    status              VARCHAR(255)  NOT NULL
        CHECK (status IN ('DRAFT', 'PENDING_REVIEW', 'APPROVED', 'REJECTED')),
    pass_score          INTEGER       NOT NULL DEFAULT 1 CHECK (pass_score >= 1),
    review_note         VARCHAR(400),
    reviewed_at         TIMESTAMP,
    reviewed_by_user_id BIGINT,
    created_at          TIMESTAMP,
    updated_at          TIMESTAMP,

    -- A decision has a decider. Without this an APPROVED quiz could exist with
    -- nobody's name on the approval, which is the one fact review exists to
    -- produce.
    CONSTRAINT ck_sponsor_quizzes_reviewed
        CHECK (status NOT IN ('APPROVED', 'REJECTED')
               OR (reviewed_at IS NOT NULL AND reviewed_by_user_id IS NOT NULL))
);

CREATE TABLE IF NOT EXISTS sponsor_quiz_questions (
    id            BIGSERIAL     PRIMARY KEY,
    quiz_id       BIGINT        NOT NULL REFERENCES sponsor_quizzes(id) ON DELETE CASCADE,
    position      INTEGER       NOT NULL,
    prompt        VARCHAR(300)  NOT NULL,
    -- Newline-separated, in the order shown. A child table would buy a join and
    -- nothing else: this is a short ordered list only ever read whole.
    options       VARCHAR(1000) NOT NULL,
    correct_index INTEGER       NOT NULL CHECK (correct_index >= 0),
    created_at    TIMESTAMP,
    updated_at    TIMESTAMP
);

CREATE INDEX IF NOT EXISTS idx_sponsor_quiz_questions_quiz
    ON sponsor_quiz_questions (quiz_id, position);

CREATE TABLE IF NOT EXISTS sponsor_promo_codes (
    id                  BIGSERIAL    PRIMARY KEY,
    mission_id          BIGINT       NOT NULL REFERENCES sponsor_missions(id),
    code                VARCHAR(64)  NOT NULL,
    claimed_by_user_id  BIGINT       REFERENCES users(id),
    claimed_at          TIMESTAMP,
    created_at          TIMESTAMP,
    updated_at          TIMESTAMP,

    CONSTRAINT uq_sponsor_promo_codes_code UNIQUE (mission_id, code),
    -- One player, one code, per mission. Nulls are distinct in Postgres, so
    -- this constrains the claimed rows and leaves the free pool alone.
    CONSTRAINT uq_sponsor_promo_codes_player UNIQUE (mission_id, claimed_by_user_id),
    CONSTRAINT ck_sponsor_promo_codes_claimed
        CHECK ((claimed_by_user_id IS NULL) = (claimed_at IS NULL))
);

CREATE INDEX IF NOT EXISTS idx_sponsor_promo_codes_free
    ON sponsor_promo_codes (mission_id, claimed_by_user_id);

CREATE TABLE IF NOT EXISTS sponsor_consents (
    id            BIGSERIAL      PRIMARY KEY,
    user_id       BIGINT         NOT NULL,
    -- No FK, like sponsor_audit_events: what somebody agreed to does not stop
    -- having happened when the company goes away.
    sponsor_id    BIGINT         NOT NULL,
    campaign_id   BIGINT,
    mission_id    BIGINT,
    purpose       VARCHAR(255)   NOT NULL CHECK (purpose IN ('NEWSLETTER')),
    -- The exact fields that leave. "marketing" is not a purpose anybody can
    -- consent to, because nobody can tell from it what they agreed to.
    shares        VARCHAR(200)   NOT NULL,
    -- The wording shown at the moment of granting, verbatim.
    text          VARCHAR(2000)  NOT NULL,
    text_version  VARCHAR(40)    NOT NULL,
    granted_at    TIMESTAMP      NOT NULL,
    withdrawn_at  TIMESTAMP,
    evidence      VARCHAR(200),
    created_at    TIMESTAMP,
    updated_at    TIMESTAMP,

    CONSTRAINT uq_sponsor_consents_purpose UNIQUE (user_id, sponsor_id, purpose)
);

CREATE INDEX IF NOT EXISTS idx_sponsor_consents_user
    ON sponsor_consents (user_id);
