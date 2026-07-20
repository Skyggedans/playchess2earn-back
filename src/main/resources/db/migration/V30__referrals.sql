-- Referral programme: a per-user invite code, one row per attributed invitee
-- (which doubles as the reward ledger — there is no wallet to move credit to,
-- so no separate transaction table), and a dedup'd link-visit counter feeding
-- the funnel's "invited" stage.
--
-- Also created by Hibernate (ddl-auto=update); guarded + idempotent. Enum
-- columns carry a CHECK matching the Kotlin enums (and the enum CHECK Hibernate
-- itself generates) so a Flyway- vs Hibernate-created table does not drift.
--
-- Nothing is added to `users`: the code lives in its own table, which keeps the
-- hand-written User.copy() extension (user/User.kt) out of the blast radius —
-- a field forgotten there is silently dropped on every update.

CREATE TABLE IF NOT EXISTS referral_codes (
    id                  BIGSERIAL PRIMARY KEY,
    user_id             BIGINT       NOT NULL REFERENCES users(id),
    code                VARCHAR(32)  NOT NULL,
    -- Opt-in: a referrer is off the monthly leaderboard until they choose in,
    -- and lands on ANON (ranked, unnamed) rather than OPTED when they do.
    leaderboard_privacy VARCHAR(255) NOT NULL DEFAULT 'HIDDEN'
        CHECK (leaderboard_privacy IN ('OPTED', 'ANON', 'HIDDEN')),
    created_at          TIMESTAMP,
    updated_at          TIMESTAMP,
    CONSTRAINT uq_referral_codes_user UNIQUE (user_id),
    CONSTRAINT uq_referral_codes_code UNIQUE (code)
);

-- One row per attributed invitee, created when they claim a code after signup.
-- uq_referrals_invitee is the "once per friend, ever" guard: an account is
-- attributed to exactly one referrer and can never be re-claimed.
--
-- reward_amount/activated_at/available_at stay NULL until the invitee finishes
-- their first paid game (status -> ACTIVE). available_at is stamped at
-- activation from ReferralProperties.clearingWindow, so clearing -> available
-- is derived at read time (available_at <= now) with no scheduled job — and a
-- later config change cannot retroactively move rows already accrued.
--
-- This table IS the reward ledger: history is a view over it. There is no
-- wallet, hence no withdrawal rows.
CREATE TABLE IF NOT EXISTS referrals (
    id            BIGSERIAL PRIMARY KEY,
    referrer_id   BIGINT       NOT NULL REFERENCES users(id),
    invitee_id    BIGINT       NOT NULL REFERENCES users(id),
    code          VARCHAR(32)  NOT NULL,
    status        VARCHAR(255) NOT NULL CHECK (status IN ('JOINED', 'ACTIVE')),
    reward_amount NUMERIC(19, 2),
    activated_at  TIMESTAMP,
    available_at  TIMESTAMP,
    created_at    TIMESTAMP,
    updated_at    TIMESTAMP,
    CONSTRAINT uq_referrals_invitee UNIQUE (invitee_id),
    -- Belt-and-braces only: Hibernate will not generate this one, so on a
    -- Hibernate-created table it is absent. The ReferralService guard is real.
    CONSTRAINT ck_referrals_not_self CHECK (referrer_id <> invitee_id)
);

CREATE INDEX IF NOT EXISTS idx_referrals_referrer ON referrals(referrer_id, created_at);
CREATE INDEX IF NOT EXISTS idx_referrals_active_month ON referrals(status, activated_at);

-- Display-only funnel input: a dedup'd count of /join/{code} opens. visitor_key
-- is a salted SHA-256 of IP + User-Agent (no raw PII at rest); the UNIQUE makes
-- a repeat open from the same device a no-op. This counter gates no reward, so
-- its inflatability costs nothing but the referrer's own vanity metric.
CREATE TABLE IF NOT EXISTS referral_visits (
    id          BIGSERIAL PRIMARY KEY,
    code        VARCHAR(32) NOT NULL,
    visitor_key VARCHAR(64) NOT NULL,
    created_at  TIMESTAMP,
    updated_at  TIMESTAMP,
    CONSTRAINT uq_referral_visits UNIQUE (code, visitor_key)
);

CREATE INDEX IF NOT EXISTS idx_referral_visits_code ON referral_visits(code);
