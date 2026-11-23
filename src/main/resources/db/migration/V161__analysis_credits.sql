-- The paid AI game analysis (EG-807): credits bought from the wallet balance,
-- one spent per round on its recap and ten coach questions.
--
-- analysis_credit_accounts holds what a player has left. It is opened with the
-- one welcome credit by INSERT ... ON CONFLICT DO NOTHING the first time
-- anything buys or spends credits for them, and a player with no row reads as
-- holding that credit. So every account, the ones that exist today included,
-- gets it exactly once, and nothing here backfills a row per user: a row for
-- every service account and arena bot would be a balance nobody will spend.
--
-- analysis_credit_entries is the credits' own append-only ledger: WELCOME,
-- PURCHASE (with the pack, its price and the client's idempotency key, unique
-- per player so a retried purchase buys once), UNLOCK and TOP_UP (with the
-- round). The money side of a purchase is a balance_transactions row of the
-- new type AI_ANALYSIS_PURCHASE under AnalysisCreditPurchase/<key>.
--
-- analysis_unlocks is one player's unlock of one round: the questions sold
-- and asked. A question is counted by a conditional UPDATE that refuses one
-- past questions_granted.
--
-- The EG-794 free daily allowance is gone; coach_question_usage stays, no
-- longer read or written.
--
-- No FK on user_id or game_id, as on the other counters and game_analyses.
-- New tables the entities map; ddl-auto alone would leave them to Hibernate,
-- which FreshDatabaseMigrationTest refuses.
CREATE TABLE IF NOT EXISTS analysis_credit_accounts (
    user_id    bigint       NOT NULL,
    balance    integer      NOT NULL,
    created_at timestamp(6),
    updated_at timestamp(6),
    CONSTRAINT analysis_credit_accounts_pkey PRIMARY KEY (user_id),
    CONSTRAINT analysis_credit_accounts_balance_check CHECK (balance >= 0)
);

CREATE TABLE IF NOT EXISTS analysis_credit_entries (
    id              bigserial     NOT NULL,
    user_id         bigint        NOT NULL,
    kind            varchar(16)   NOT NULL,
    credits         integer       NOT NULL,
    balance_after   integer       NOT NULL,
    pack_id         varchar(32),
    price_usd       numeric(38, 2),
    game_id         varchar(255),
    round_number    integer,
    idempotency_key varchar(64),
    created_at      timestamp(6),
    updated_at      timestamp(6),
    CONSTRAINT analysis_credit_entries_pkey PRIMARY KEY (id),
    CONSTRAINT uq_analysis_credit_entries_key UNIQUE (user_id, idempotency_key),
    CONSTRAINT analysis_credit_entries_kind_check CHECK (kind IN ('WELCOME', 'PURCHASE', 'UNLOCK', 'TOP_UP'))
);

CREATE INDEX IF NOT EXISTS idx_analysis_credit_entries_user ON analysis_credit_entries (user_id, created_at);

CREATE TABLE IF NOT EXISTS analysis_unlocks (
    user_id           bigint       NOT NULL,
    game_id           varchar(255) NOT NULL,
    round_number      integer      NOT NULL,
    questions_granted integer      NOT NULL,
    questions_used    integer      NOT NULL,
    credits_spent     integer      NOT NULL,
    created_at        timestamp(6),
    updated_at        timestamp(6),
    CONSTRAINT analysis_unlocks_pkey PRIMARY KEY (user_id, game_id, round_number),
    CONSTRAINT analysis_unlocks_questions_check CHECK (questions_used >= 0 AND questions_used <= questions_granted)
);

-- The new money movement. Hibernate wrote balance_transactions_type_check once
-- and never widens it, so without this every purchase would fail to write its
-- debit -- and roll back. BalanceTxTypeCheckMigrationTest asserts against
-- BalanceTxType.entries, and its LATEST_WIDENING moves to this file.
DO $$
BEGIN
    IF to_regclass('public.balance_transactions') IS NOT NULL THEN
        ALTER TABLE balance_transactions DROP CONSTRAINT IF EXISTS balance_transactions_type_check;

        ALTER TABLE balance_transactions ADD CONSTRAINT balance_transactions_type_check
            CHECK (type IN (
                'CRYPTO_DEPOSIT',
                'CRYPTO_WITHDRAWAL',
                'FIAT_DEPOSIT',
                'FIAT_WITHDRAWAL',
                'GAME_RESERVE',
                'GAME_RESERVE_RELEASE',
                'GAME_WIN',
                'GAME_LOSS',
                'PUZZLE_WIN',
                'PUZZLE_LOSS',
                'TOURNAMENT_WIN',
                'TOURNAMENT_LOSS',
                'COMMISSION',
                'REFERRAL_BONUS',
                'ADJUSTMENT',
                'FAIRPLAY_CLAWBACK',
                'FAIRPLAY_REFUND',
                'SPONSORSHIP_SPEND',
                'SPONSORSHIP_FEE',
                'MISSION_REWARD',
                'MODERATOR_BOND_SLASHED',
                'CANCEL_PENALTY',
                'FAIRPLAY_CLAWBACK_RETURN',
                'FAIRPLAY_FINE',
                'MODERATOR_FEE',
                'FAIRPLAY_FINE_RETURN',
                'AI_ANALYSIS_PURCHASE'
            ));
    END IF;
END $$;
