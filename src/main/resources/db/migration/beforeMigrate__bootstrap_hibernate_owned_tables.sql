-- Bootstrap for an EMPTY database. A Flyway callback, not a migration.
--
-- Ten tables were never created by any migration: users, user_roles, lobby,
-- games, moves, chat_messages, notifications, tokens, complaints and
-- game_recording. Production got them from Hibernate's `ddl-auto: update`,
-- which Spring Boot runs AFTER Flyway — so every migration that touches them
-- is guarded with to_regclass() and silently skips on a database where they do
-- not exist yet, and V12 (the first unguarded `REFERENCES users(id)`) dies on a
-- fresh database with `relation "users" does not exist`. Nothing could ever
-- boot against an empty ./data.
--
-- This script runs once, before V1, on a database that has none of those
-- tables and no applied migration, and creates them in the shape the entities
-- describe today (frozen at V116). Every later migration then finds what it
-- expects: the ADD COLUMN IF NOT EXISTS statements are no-ops, the guarded
-- blocks execute instead of skipping, V2 creates game_rounds itself (its CREATE
-- TABLE sits inside the `games` guard), and V8 can add games_status_check
-- because it is the one CHECK deliberately left out below — V8 adds it without
-- a DROP IF EXISTS, V51 rewrites it, and a bootstrap that carried it would fail
-- V8 with duplicate_object. Likewise moves and game_recording get no foreign
-- key to game_rounds and chat_messages none to moves: V2 and V3 add those under
-- their own names (fk_moves_round, fk_game_recording_round,
-- fk_chat_messages_game_move_round) and would otherwise leave a duplicate.
--
-- Column types are Hibernate's, not the migrations' where the two disagree
-- (users.title: V111 says VARCHAR(16), the entity says 255; games.stake_amount:
-- V51 says NUMERIC(19,2), the entity says (38,2)). Hibernate 6.6's `ddl-auto:
-- update` ALTERs a column to the entity's type at boot, so production carries
-- the entity's type whatever the migration declared — see
-- src/test/resources/db/hibernate-type-drift.txt for every column this
-- happens to. Constraint names are the ones Hibernate derives (uk…/fk…
-- hashes): `ddl-auto: update` looks a unique key up by NAME and re-creates any it cannot find, so
-- the names are what keep the first boot's schema update silent. The 71
-- `<table>_seq` sequences are Hibernate's too — one per entity with
-- GenerationType.AUTO — and exist here for the same reason.
--
-- On production, dev, and any database that ever had these tables this script
-- returns at the first IF and changes nothing. It is not versioned: Flyway
-- never records it in flyway_schema_history and never checksums it, so it can
-- be edited without a repair — but it should not be: it is FROZEN AT V116.
-- Future schema changes go into V117+, including CREATE SEQUENCE IF NOT EXISTS
-- <table>_seq INCREMENT BY 50 for any new AUTO-id entity, and any ADD
-- CONSTRAINT on these tables must be preceded by DROP CONSTRAINT IF EXISTS
-- (the V8 lesson), so that the fresh path and the upgrade path stay one path.
--
-- Two replicas boot together in production; the advisory lock serialises them
-- and the loser returns at the first IF. Proven by
-- MigrateFromEmptyDatabaseRawTest and FreshDatabaseMigrationTest.
DO $$
DECLARE
    applied integer;
BEGIN
    PERFORM pg_advisory_xact_lock(hashtext('pc2e-schema-bootstrap'));

    -- Any database that has ever had the base tables: production, dev, a
    -- replica that lost the race above. Nothing to do.
    IF to_regclass('public.users') IS NOT NULL THEN
        RETURN;
    END IF;

    -- A database with applied migrations but no users table is a test slice
    -- (baseline at V(n) over a hand-made table), never a real deployment.
    -- A lone `0` baseline row is different: that is Modulith's event
    -- publication table having been created before Flyway looked, and the
    -- database is still empty in every way that matters.
    IF to_regclass('public.flyway_schema_history') IS NOT NULL THEN
        SELECT count(*) INTO applied
        FROM flyway_schema_history
        WHERE version IS NOT NULL AND version <> '0';

        IF applied > 0 THEN
            RETURN;
        END IF;
    END IF;

    RAISE NOTICE 'pc2e: empty database - creating the Hibernate-owned base tables before V1';

    CREATE TABLE IF NOT EXISTS users (
        id                      bigint NOT NULL,
        created_at              timestamp(6),
        updated_at              timestamp(6),
        avatar_url              varchar(255),
        bio                     varchar(255),
        country                 varchar(255),
        ecf                     varchar(255),
        email                   varchar(255),
        enabled                 boolean,
        fide                    varchar(255),
        first_name              varchar(255),
        last_name               varchar(255),
        nickname                varchar(255),
        password                varchar(255),
        provider                varchar(255),
        rating                  integer,
        uscf                    varchar(255),
        twitch                  varchar(255),
        youtube                 varchar(255),
        x                       varchar(255),
        discord                 varchar(255),
        reputation              integer NOT NULL DEFAULT 80,
        onboarding_completed_at timestamp,
        lichess                 varchar(255),
        chessdotcom             varchar(255),
        email_confirmed_at      timestamp(6),
        title                   varchar(255),
        CONSTRAINT users_pkey PRIMARY KEY (id),
        CONSTRAINT uk2ty1xmrrgtn89xt7kyxx6ta7h UNIQUE (nickname),
        CONSTRAINT uk6dotkott2kjsp8vw4d0m25fb7 UNIQUE (email),
        CONSTRAINT users_provider_check
            CHECK (provider IS NULL OR provider IN ('LOCAL', 'GOOGLE', 'FACEBOOK', 'WALLET'))
    );

    CREATE TABLE IF NOT EXISTS user_roles (
        user_id bigint NOT NULL,
        roles   varchar(255),
        CONSTRAINT fkhfh9dx7w3ubf1co1vdev94g3f FOREIGN KEY (user_id) REFERENCES users (id),
        CONSTRAINT user_roles_roles_check
            CHECK (roles IN ('ANONYMOUS', 'USER', 'MODERATOR', 'ADMIN'))
    );

    CREATE TABLE IF NOT EXISTS lobby (
        id                    varchar(255) NOT NULL,
        created_at            timestamp(6),
        updated_at            timestamp(6),
        accepted_nickname     varchar(255),
        bet                   numeric(38, 2),
        commission            numeric(38, 2),
        creator_nickname      varchar(255),
        nickname_to_challenge varchar(255),
        rating_range_max      integer,
        rating_range_min      integer,
        recordable            boolean,
        side                  varchar(255),
        status                varchar(255),
        "time"                integer,
        time_increment        integer,
        time_limit            varchar(255),
        type                  varchar(255),
        variant               varchar(255),
        black_player_id       bigint,
        creator_id            bigint,
        white_player_id       bigint,
        tournament_id         varchar(16),
        CONSTRAINT lobby_pkey PRIMARY KEY (id),
        CONSTRAINT fkaxn5rjotb8dtnoi9yt76nmgpy FOREIGN KEY (black_player_id) REFERENCES users (id),
        CONSTRAINT fkp5yke47k5oe5k8fb2jmxs6qxc FOREIGN KEY (creator_id) REFERENCES users (id),
        CONSTRAINT fkqwu76myg3i62kfw29i7or9g19 FOREIGN KEY (white_player_id) REFERENCES users (id),
        CONSTRAINT lobby_side_check CHECK (side IN ('RANDOM', 'WHITE', 'BLACK')),
        CONSTRAINT lobby_status_check CHECK (status IN ('WAIT', 'ACCEPTED', 'CANCELED')),
        CONSTRAINT lobby_time_limit_check CHECK (time_limit IN ('LIMITED', 'UNLIMITED')),
        CONSTRAINT lobby_type_check CHECK (type IN ('PUBLIC', 'CHALLENGE', 'TOURNAMENT')),
        CONSTRAINT lobby_variant_check CHECK (variant IN (
            'CLASSIC', 'CRAZY_HOUSE', 'CHESS_960', 'KING_OF_HILL', 'THREE_CHECK',
            'ANTICHESS', 'ATOMIC', 'HORDE', 'RACING_KINGS'
        ))
    );

    -- No games_status_check: V8 adds it (see the header).
    CREATE TABLE IF NOT EXISTS games (
        id                    varchar(255) NOT NULL,
        created_at            timestamp(6),
        updated_at            timestamp(6),
        black_player_nickname varchar(255),
        black_player_score    integer,
        black_player_time     integer,
        current_round_number  integer NOT NULL DEFAULT 1,
        current_side          varchar(255),
        fen                   varchar(255),
        full_moves            integer,
        half_moves            integer,
        offer_nickname        varchar(255),
        rematch_offered       boolean,
        sans                  varchar(255),
        status                varchar(255),
        time_limit            varchar(255),
        times_played          integer,
        white_player_nickname varchar(255),
        white_player_score    integer,
        white_player_time     integer,
        winner_side           varchar(255),
        evaluation_cp         integer,
        evaluation_mate       integer,
        evaluation_depth      integer,
        evaluation_best_move  varchar(255),
        evaluation_engine     varchar(255),
        white_rating_delta    integer,
        black_rating_delta    integer,
        duration_ms           bigint,
        stake_amount          numeric(38, 2),
        rake_amount           numeric(38, 2),
        settled               boolean,
        concluded_by          varchar(255),
        settled_at            timestamp,
        conclusion_reason     varchar(255),
        CONSTRAINT games_pkey PRIMARY KEY (id),
        CONSTRAINT fkqmkxybssx9rdd4grtvcqpvfh4 FOREIGN KEY (id) REFERENCES lobby (id),
        CONSTRAINT games_conclusion_reason_check CHECK (conclusion_reason IS NULL OR conclusion_reason IN (
            'CHECKMATE', 'RESIGNATION', 'TIMEOUT', 'DISCONNECT', 'AGREEMENT',
            'STALEMATE', 'FIFTY_MOVE', 'INSUFFICIENT_MATERIAL', 'ABORTED'
        )),
        CONSTRAINT games_current_side_check CHECK (current_side IN ('WHITE', 'BLACK')),
        CONSTRAINT games_time_limit_check CHECK (time_limit IN ('LIMITED', 'UNLIMITED')),
        CONSTRAINT games_winner_side_check CHECK (winner_side IN ('WHITE', 'BLACK'))
    );

    -- No foreign key to game_rounds: V2 creates that table and adds
    -- fk_moves_round. The primary key is already in V2's column order.
    CREATE TABLE IF NOT EXISTS moves (
        number               integer NOT NULL,
        round_number         integer NOT NULL,
        created_at           timestamp(6),
        updated_at           timestamp(6),
        black_player_time    integer,
        from_square          varchar(255),
        is_drop              boolean,
        piece                char(1),
        san                  varchar(255),
        side                 varchar(255),
        "time"               bigint,
        to_square            varchar(255),
        uci                  varchar(255),
        video_offset_ms      bigint,
        white_player_time    integer,
        game_id              varchar(255) NOT NULL,
        evaluation_cp        integer,
        evaluation_mate      integer,
        evaluation_depth     integer,
        evaluation_best_move varchar(255),
        evaluation_engine    varchar(255),
        CONSTRAINT moves_pkey PRIMARY KEY (game_id, round_number, number),
        CONSTRAINT fkjv33kkwwhe6121266nmuk7y1d FOREIGN KEY (game_id) REFERENCES games (id),
        CONSTRAINT moves_side_check CHECK (side IN ('WHITE', 'BLACK'))
    );

    -- No foreign key to moves: V2 and V3 add fk_chat_messages_game_move_round.
    CREATE TABLE IF NOT EXISTS chat_messages (
        id                     uuid NOT NULL,
        created_at             timestamp(6),
        updated_at             timestamp(6),
        content                text,
        read                   boolean,
        type                   varchar(255),
        from_user_id           bigint,
        game_id                varchar(255),
        game_move_game_id      varchar(255),
        game_move_number       integer,
        to_user_id             bigint,
        game_move_round_number integer,
        reply_to_id            uuid,
        lobby_game_id          varchar(255) NOT NULL,
        system_code            varchar(255),
        params                 jsonb NOT NULL DEFAULT '{}'::jsonb,
        hidden                 boolean NOT NULL DEFAULT false,
        hidden_by_case_id      bigint,
        CONSTRAINT chat_messages_pkey PRIMARY KEY (id),
        CONSTRAINT fk75mj8avbg52l1thht37apc8ja FOREIGN KEY (game_id) REFERENCES games (id),
        CONSTRAINT fkbrvto53oo11ra25g8y5ynlojw FOREIGN KEY (reply_to_id) REFERENCES chat_messages (id),
        CONSTRAINT fkh9kqqevckkn1qo974dctny1fn FOREIGN KEY (to_user_id) REFERENCES users (id),
        CONSTRAINT fkjso027m9xea0jbskuulqn0gna FOREIGN KEY (from_user_id) REFERENCES users (id),
        CONSTRAINT chat_messages_type_check
            CHECK (type IN ('PRIVATE', 'IN_GAME', 'SPECTATOR', 'SYSTEM', 'TOURNAMENT'))
    );

    CREATE TABLE IF NOT EXISTS notifications (
        id            bigint NOT NULL,
        created_at    timestamp(6),
        updated_at    timestamp(6),
        message       varchar(255),
        read          boolean,
        type          varchar(255),
        from_user_id  bigint,
        lobby_game_id varchar(255),
        to_user_id    bigint,
        target_id     varchar(255),
        CONSTRAINT notifications_pkey PRIMARY KEY (id),
        CONSTRAINT fk9u6rfqx9lueovqy0a5mcccsfg FOREIGN KEY (to_user_id) REFERENCES users (id),
        CONSTRAINT fkpalb3w8yony75cf2odwxks4ns FOREIGN KEY (from_user_id) REFERENCES users (id),
        CONSTRAINT fkpcdphlojf5kmiefnoji4g1pug FOREIGN KEY (lobby_game_id) REFERENCES lobby (id),
        CONSTRAINT notifications_type_check CHECK (type IN (
            'INVITE_TO_GAME', 'GAME_ACCEPTED', 'GAME_DECLINED', 'FRIENDSHIP_REQUESTED',
            'FRIENDSHIP_ACCEPTED', 'FRIENDSHIP_REMOVED', 'FRIENDSHIP_DECLINED', 'FOLLOWED',
            'TRIBUNAL_VERDICT', 'TRIBUNAL_CASE_OPENED', 'TRIBUNAL_APPEAL_DECIDED',
            'FAIRPLAY_REFUND_PAID', 'TOURNAMENT_GAME_READY', 'TOURNAMENT_PRIZE_WON',
            'AUTO_WITHDRAWAL_FILED', 'AUTO_WITHDRAWAL_APPROVED', 'AUTO_WITHDRAWAL_PAUSED',
            'YOUR_MOVE', 'TOURNAMENT_STARTING', 'GAME_STAKE_WON', 'GAME_STAKE_LOST',
            'DEPOSIT_CREDITED', 'RESPONSIBLE_LIMIT_RAISED', 'RESPONSIBLE_BREAK_ENDED',
            'SPONSOR_INVITE', 'SPONSORSHIP_SETTLED', 'DIRECT_MESSAGE', 'KYC_APPROVED',
            'KYC_REJECTED'
        ))
    );

    CREATE INDEX IF NOT EXISTS idx_notifications_to_user_created
        ON notifications (to_user_id, created_at);

    CREATE TABLE IF NOT EXISTS tokens (
        id         bigint NOT NULL,
        created_at timestamp(6),
        updated_at timestamp(6),
        token      varchar(255),
        user_id    bigint,
        type       varchar(255),
        expires_at timestamp(6),
        CONSTRAINT tokens_pkey PRIMARY KEY (id),
        CONSTRAINT uq_tokens_token UNIQUE (token)
    );

    CREATE INDEX IF NOT EXISTS idx_tokens_user_type ON tokens (user_id, type);

    CREATE TABLE IF NOT EXISTS complaints (
        id         bigint NOT NULL,
        created_at timestamp(6),
        updated_at timestamp(6),
        active     boolean,
        created_by varchar(255),
        game_id    varchar(255),
        nickname   varchar(255),
        reason     varchar(255),
        status     varchar(255),
        CONSTRAINT complaints_pkey PRIMARY KEY (id),
        CONSTRAINT complaints_status_check
            CHECK (status IN ('PENDING', 'REVIEWED', 'APPROVED', 'REJECTED'))
    );

    -- No foreign key to game_rounds: V2 adds fk_game_recording_round (and a
    -- second UNIQUE on the same pair, uq_game_recording_round, next to the one
    -- Hibernate named — production carries both).
    CREATE TABLE IF NOT EXISTS game_recording (
        id                   varchar(255) NOT NULL,
        created_at           timestamp(6),
        updated_at           timestamp(6),
        duration_ms          bigint,
        egress_id            varchar(255),
        error                varchar(1024),
        file_size_bytes      bigint,
        game_id              varchar(255) NOT NULL,
        location             varchar(255),
        recording_ended_at   timestamptz(6),
        recording_started_at timestamptz(6),
        round_number         integer NOT NULL,
        s3key                varchar(255),
        status               varchar(255) NOT NULL,
        CONSTRAINT game_recording_pkey PRIMARY KEY (id),
        CONSTRAINT ukfwa7w148l66sw8cd2lgjuey65 UNIQUE (game_id, round_number),
        CONSTRAINT ukm80c815crm379eelnjlstn0n4 UNIQUE (egress_id),
        CONSTRAINT game_recording_status_check CHECK (status IN (
            'REQUESTING', 'STARTING', 'RECORDING', 'FINALIZING', 'COMPLETED', 'FAILED'
        ))
    );

    -- Hibernate's id sequences, one per GenerationType.AUTO entity. The tables
    -- Flyway creates use BIGSERIAL defaults, but the entities allocate ids from
    -- these; V67 advances them past whatever the seed data inserted.
    CREATE SEQUENCE IF NOT EXISTS account_link_cluster_members_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS account_link_clusters_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS account_links_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS account_locks_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS balance_transactions_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS camera_presence_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS chat_mutes_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS chat_reports_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS collusion_addresses_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS collusion_findings_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS complaints_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS crypto_addresses_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS crypto_auto_withdrawals_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS crypto_deposit_intents_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS crypto_deposits_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS crypto_sync_state_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS crypto_withdrawal_confirmations_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS crypto_withdrawals_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS device_tokens_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS direct_conversations_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS fairplay_refunds_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS follows_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS friendships_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS geo_waitlist_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS kyc_documents_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS kyc_verifications_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS linked_chess_accounts_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS maintenance_windows_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS notifications_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS puzzle_attempts_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS puzzle_rating_history_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS puzzle_ratings_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS puzzle_session_players_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS puzzle_stats_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS puzzles_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS rating_history_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS referral_codes_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS referral_visits_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS referrals_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS reputation_events_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS responsible_breaks_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS responsible_limit_changes_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS responsible_limits_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS sponsor_audit_events_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS sponsor_campaign_events_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS sponsor_campaigns_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS sponsor_consents_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS sponsor_members_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS sponsor_mission_claims_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS sponsor_missions_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS sponsor_promo_codes_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS sponsor_quiz_questions_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS sponsor_quizzes_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS sponsor_settlements_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS sponsor_visits_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS sponsors_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS tokens_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS tournament_pairings_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS tournament_players_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS tournament_reminders_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS tribunal_calibration_answers_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS tribunal_calibration_sessions_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS tribunal_cases_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS tribunal_moderator_bonds_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS tribunal_votes_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS trophy_progress_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS user_balances_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS user_ratings_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS user_settings_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS user_wallets_seq START WITH 1 INCREMENT BY 50;
    CREATE SEQUENCE IF NOT EXISTS users_seq START WITH 1 INCREMENT BY 50;
END $$;
