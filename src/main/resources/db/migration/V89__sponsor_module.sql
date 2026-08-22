-- Sponsorship: the brand as a company, the people who act for it, and the
-- campaigns it funds.
--
-- WHY A BRAND IS NOT A USER
--
-- The obvious shortcut is a shadow `users` row per brand: it would inherit the
-- balance, the auth and the avatar for free. It is the wrong shortcut. That row
-- would appear in player search, in ratings, in presence, in the profiles
-- sitemap and in every notification fan-out, and — the part that matters — it
-- could sit down at a board. "A sponsor profile can never play and can never
-- bet" is the first invariant of the design, and the only way to keep it is for
-- a brand not to be an account at all.
--
-- WHY THERE IS NO BALANCE COLUMN HERE
--
-- A `sponsors.escrow_usd` would be a second custody ledger sitting beside
-- `user_balances`, and `MoneyService.totalCustodyUsd()` — the one number we
-- reconcile against — would stop being the truth. Worse, funding it would have
-- to go through `debitUpTo`, which is deliberately ungated by `money.enforce`
-- and deliberately forgiving (it takes what it can rather than failing), and
-- neither property is wanted for a top-up.
--
-- So the brand's money sits on the balance of exactly one member, flagged
-- `is_billing`, under the ordinary reserve/release path. The dashboard says so
-- in those words. `uq_sponsor_billing` below is a PARTIAL unique index because
-- that is the only way to write "exactly one billing member per brand" at this
-- level; the service keeps it true under ordinary use, the index keeps it true
-- under a double submit.
--
-- WHY AN AUDIT TABLE
--
-- A brand cannot act — only a member can. `sponsor_audit_events` is what makes
-- "every brand action is signed by a user" checkable rather than aspirational.
-- Both ids are plain scalars with no FK, deliberately: the row has to outlive a
-- CLOSED brand and a deleted account alike, the same reasoning
-- `account_locks.case_id` gives for not referencing `tribunal_cases`.
--
-- WHY THE CAMPAIGN MONEY IS FOUR COLUMNS
--
-- promised / committed / spent / refunded, not one net figure. A brand
-- reconciles against what it said it would spend, what actually reached a
-- winner and what came back, and a single number answers none of those. This is
-- the argument V85 makes for `fairplay_refunds`, applied to the other side of
-- the same transaction.
--
-- `sponsor_campaigns.funded_by_user_id` captures who was billing at the moment
-- of funding rather than reading the flag at settlement. Billing changes hands;
-- the balance that was actually held must not.
--
-- ENUM CHECKS
--
-- Written here because `ddl-auto=update` will not create them, and taken
-- deliberately despite V47's argument that enum CHECKs cost a migration each
-- time they widen (`notifications.type` has been widened twelve times). These
-- four columns gate money and public visibility; a typo'd status that silently
-- persists would make a brand spendable or a page public. Adding a value to any
-- of them REQUIRES a follow-up DROP + re-ADD migration.
--
-- Guarded and idempotent throughout. Hibernate creates the same tables
-- afterwards and finds them already there.

CREATE TABLE IF NOT EXISTS sponsors (
    id               BIGSERIAL     PRIMARY KEY,
    slug             VARCHAR(64)   NOT NULL,
    name             VARCHAR(80)   NOT NULL,
    legal_name       VARCHAR(160),
    about            VARCHAR(600),
    category         VARCHAR(255)  NOT NULL
        CHECK (category IN ('AVIATION_TRAVEL', 'TECH', 'RETAIL', 'FINANCE', 'EDUCATION',
                            'MEDIA', 'GAMING', 'SPORTS', 'FOOD_DRINK', 'OTHER',
                            'BETTING', 'ALCOHOL', 'TOBACCO', 'CRYPTO_UNVERIFIED')),
    status           VARCHAR(255)  NOT NULL
        CHECK (status IN ('DRAFT', 'PENDING_REVIEW', 'VERIFIED', 'RESTRICTED',
                          'REJECTED', 'CLOSED')),
    logo_url         VARCHAR(512),
    accent           VARCHAR(16),
    website          VARCHAR(200),
    headquarters     VARCHAR(120),
    perk_code        VARCHAR(40),
    perk_description VARCHAR(300),
    perk_valid_until TIMESTAMP,
    verified_at      TIMESTAMP,
    -- Set on the first settled event, not on registration: a brand that
    -- registered and never funded anything has not been a sponsor since
    -- anything.
    sponsor_since    TIMESTAMP,
    closed_at        TIMESTAMP,
    created_at       TIMESTAMP,
    updated_at       TIMESTAMP,

    CONSTRAINT uq_sponsors_slug UNIQUE (slug)
);

-- Backs the public directory. Partial because verified brands are a small
-- minority of the rows and every other status is private.
CREATE INDEX IF NOT EXISTS idx_sponsors_public
    ON sponsors (status, name) WHERE status = 'VERIFIED';

CREATE TABLE IF NOT EXISTS sponsor_members (
    id                 BIGSERIAL    PRIMARY KEY,
    sponsor_id         BIGINT       NOT NULL REFERENCES sponsors(id),
    user_id            BIGINT       NOT NULL REFERENCES users(id),
    role               VARCHAR(255) NOT NULL
        CHECK (role IN ('OWNER', 'MANAGER', 'FINANCE', 'ANALYST')),
    is_billing         BOOLEAN      NOT NULL DEFAULT FALSE,
    -- Scalar, no FK: the inviter may close their account without orphaning this.
    invited_by_user_id BIGINT,
    accepted_at        TIMESTAMP,
    created_at         TIMESTAMP,
    updated_at         TIMESTAMP,

    CONSTRAINT uq_sponsor_members UNIQUE (sponsor_id, user_id),
    -- Only a role that may commit money may hold the money.
    CONSTRAINT ck_sponsor_members_billing_role
        CHECK (NOT is_billing OR role IN ('OWNER', 'FINANCE'))
);

CREATE INDEX IF NOT EXISTS idx_sponsor_members_user ON sponsor_members (user_id);

-- Exactly one billing member per brand. There is no other way to say this.
CREATE UNIQUE INDEX IF NOT EXISTS uq_sponsor_billing
    ON sponsor_members (sponsor_id) WHERE is_billing;

CREATE TABLE IF NOT EXISTS sponsor_campaigns (
    id                 BIGSERIAL      PRIMARY KEY,
    sponsor_id         BIGINT         NOT NULL REFERENCES sponsors(id),
    name               VARCHAR(120)   NOT NULL,
    status             VARCHAR(255)   NOT NULL
        CHECK (status IN ('DRAFT', 'LIVE', 'COMPLETED', 'CANCELLED')),
    prize_boost_budget NUMERIC(19, 2) NOT NULL DEFAULT 0 CHECK (prize_boost_budget >= 0),
    fee_amount         NUMERIC(19, 2) NOT NULL DEFAULT 0 CHECK (fee_amount        >= 0),
    committed_boost    NUMERIC(19, 2) NOT NULL DEFAULT 0 CHECK (committed_boost   >= 0),
    spent_boost        NUMERIC(19, 2) NOT NULL DEFAULT 0 CHECK (spent_boost       >= 0),
    refunded_boost     NUMERIC(19, 2) NOT NULL DEFAULT 0 CHECK (refunded_boost    >= 0),
    funded_by_user_id  BIGINT         REFERENCES users(id),
    funded_at          TIMESTAMP,
    settled_at         TIMESTAMP,
    created_at         TIMESTAMP,
    updated_at         TIMESTAMP,

    -- A campaign may not commit more than it promised. This is the database
    -- half of "escrow covers 100% of what the campaign advertises".
    CONSTRAINT ck_sponsor_campaigns_committed
        CHECK (committed_boost <= prize_boost_budget),
    -- Live means funded, and funded means somebody's balance is carrying it.
    CONSTRAINT ck_sponsor_campaigns_funded
        CHECK (status <> 'LIVE' OR (funded_at IS NOT NULL AND funded_by_user_id IS NOT NULL))
);

CREATE INDEX IF NOT EXISTS idx_sponsor_campaigns_sponsor
    ON sponsor_campaigns (sponsor_id, id);

-- Guarded on `tournaments` for the reason V86 gives about a bare ALTER: a
-- foreign key to a table that is not there aborts the whole migration, which
-- makes every migration downstream of it unrunnable in isolation — including
-- the ones the migration tests replay from a baseline. In a full run V47 has
-- long since created it and this branch always fires.
DO $$
BEGIN
    IF to_regclass('public.tournaments') IS NULL THEN
        RETURN;
    END IF;

    CREATE TABLE IF NOT EXISTS sponsor_campaign_events (
        id              BIGSERIAL      PRIMARY KEY,
        campaign_id     BIGINT         NOT NULL REFERENCES sponsor_campaigns(id),
        -- Matches tournaments.id, which is a short generated string, not a bigint.
        tournament_id   VARCHAR(16)    NOT NULL REFERENCES tournaments(id),
        boost           NUMERIC(19, 2) NOT NULL DEFAULT 0 CHECK (boost           >= 0),
        escrowed_at     TIMESTAMP,
        paid_amount     NUMERIC(19, 2) NOT NULL DEFAULT 0 CHECK (paid_amount     >= 0),
        refunded_amount NUMERIC(19, 2) NOT NULL DEFAULT 0 CHECK (refunded_amount >= 0),
        created_at      TIMESTAMP,
        updated_at      TIMESTAMP,

        -- One event belongs to at most one campaign. This is the double-count
        -- guard: a settlement replayed cannot be booked twice.
        CONSTRAINT uq_sponsor_campaign_events_tournament UNIQUE (tournament_id),
        -- What was paid out plus what came back can never exceed what was promised.
        CONSTRAINT ck_sponsor_campaign_events_settled
            CHECK (paid_amount + refunded_amount <= boost)
    );
END $$;

CREATE TABLE IF NOT EXISTS sponsor_audit_events (
    id            BIGSERIAL    PRIMARY KEY,
    sponsor_id    BIGINT       NOT NULL,
    actor_user_id BIGINT,
    action        VARCHAR(64)  NOT NULL,
    detail        VARCHAR(400),
    created_at    TIMESTAMP,
    updated_at    TIMESTAMP
);

CREATE INDEX IF NOT EXISTS idx_sponsor_audit_events_sponsor
    ON sponsor_audit_events (sponsor_id, id);
