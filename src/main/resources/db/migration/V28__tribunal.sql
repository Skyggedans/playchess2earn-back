-- Community-moderation (Tribunal) case engine: a case, its up-to-5 blind
-- reviewer votes, and the moderator opt-in roster.
--
-- Also created by Hibernate (ddl-auto=update); guarded + idempotent. Enum
-- columns carry a CHECK matching the Kotlin enums (and Hibernate's own generated
-- enum CHECK) so a Flyway- vs Hibernate-created table does not drift. A GUILTY
-- verdict applies its reputation penalty via the reputation module
-- (reputation_events.case_id references a case id here — a scalar, no FK).
-- Moderator membership is the UserRole.MODERATOR role (no roster table here);
-- reviewer accuracy is computed live from tribunal_votes vs resolved verdicts.

CREATE TABLE IF NOT EXISTS tribunal_cases (
    id                BIGSERIAL PRIMARY KEY,
    game_id           VARCHAR(255),                -- scalar game ref, no FK
    complaint_id      BIGINT,                      -- scalar complaint ref, no FK
    type              VARCHAR(255) NOT NULL
        CHECK (type IN ('CHAT_ABUSE', 'SANDBAGGING', 'WIN_TRADING', 'MULTI_ACCOUNTING', 'ENGINE_ASSISTANCE')),
    accused_nickname  VARCHAR(255) NOT NULL,
    reporter_nickname VARCHAR(255),
    evidence          TEXT,
    stake             NUMERIC(19, 2),
    status            VARCHAR(255) NOT NULL
        CHECK (status IN ('OPEN', 'RESOLVED', 'ESCALATED')),
    verdict           VARCHAR(255)
        CHECK (verdict IN ('GUILTY', 'NOT_GUILTY')),
    penalty_summary   TEXT,
    opened_at         TIMESTAMP,
    closes_at         TIMESTAMP,
    resolved_at       TIMESTAMP,
    created_at        TIMESTAMP,
    updated_at        TIMESTAMP
);

CREATE INDEX IF NOT EXISTS idx_tribunal_cases_status ON tribunal_cases(status, closes_at);
CREATE INDEX IF NOT EXISTS idx_tribunal_cases_accused ON tribunal_cases(accused_nickname);

-- One row per assigned reviewer. Vote/rationale/sealed_at stay NULL until the
-- reviewer seals; "X/5 votes in" = count(sealed_at is not null). Blind: other
-- reviewers' vote/rationale are hidden by the query layer until the verdict.
CREATE TABLE IF NOT EXISTS tribunal_votes (
    id                BIGSERIAL PRIMARY KEY,
    case_id           BIGINT NOT NULL REFERENCES tribunal_cases(id),
    reviewer_nickname VARCHAR(255) NOT NULL,
    vote              VARCHAR(255)
        CHECK (vote IN ('GUILTY', 'NOT_GUILTY', 'ABSTAIN')),
    rationale         TEXT,
    sealed_at         TIMESTAMP,
    created_at        TIMESTAMP,
    updated_at        TIMESTAMP,
    CONSTRAINT uq_tribunal_votes UNIQUE (case_id, reviewer_nickname)
);

CREATE INDEX IF NOT EXISTS idx_tribunal_votes_case ON tribunal_votes(case_id);
CREATE INDEX IF NOT EXISTS idx_tribunal_votes_reviewer ON tribunal_votes(reviewer_nickname);
