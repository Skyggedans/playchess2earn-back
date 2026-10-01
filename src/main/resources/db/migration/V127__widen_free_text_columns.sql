-- Free text that outgrew varchar(255) (EG-500).
--
-- An entity String with a bare @Column is varchar(255), and `ddl-auto: update`
-- gives every database the entity's type at boot -- narrowing columns that
-- earlier migrations had declared TEXT or wider. Every column below held less
-- than what is written to it, and a longer value failed its insert or update
-- with "value too long for type character varying(255)":
--
--   games.sans, game_rounds.sans    the whole SAN list, written again on every
--                                   move: a game stopped around move 30
--   tribunal_cases.evidence,        prose, TEXT in V28 -- a long report could
--   tribunal_cases.penalty_summary, not open a case, a long rationale could
--   tribunal_votes.rationale        not seal a vote
--   auth_sessions.user_agent        SessionService keeps 1024 (V26's width):
--                                   a longer User-Agent failed the sign-in
--   account_links.detail_value      `ip|user-agent`, up to 1070 with the above
--   users.avatar_url                Google's picture URL, as long as it comes
--   collusion_findings.review_note, an admin's notes
--   collusion_addresses.note
--   users.bio                       the profile form takes 5000
--   complaints.reason,              the forms take 500
--   chat_reports.reason
--   tournaments.sponsor_logo_url    copied from sponsors.logo_url, 512 wide
--   device_tokens.token             V25 declared 512
--
-- The entities now declare these types. Hibernate would not have widened the
-- text ones itself: it compares a `text` column by type alone, and to the
-- driver varchar and text are one type -- so this migration, not ddl-auto, is
-- what makes them text, here and on a fresh database. Widening a varchar is a
-- catalogue change in Postgres -- no table rewrite, no scan, no index rebuild --
-- so each statement is instant.
--
-- Guarded like V125/V126; on a fresh database the bootstrap callback and the
-- earlier migrations have created every table by now, and an ALTER of a column
-- that already has its type (game_rounds.sans, the tribunal texts,
-- auth_sessions.user_agent, device_tokens.token) changes nothing.
DO $$
BEGIN
    IF to_regclass('public.games') IS NOT NULL THEN
        ALTER TABLE games ALTER COLUMN sans TYPE text;
    END IF;

    IF to_regclass('public.game_rounds') IS NOT NULL THEN
        ALTER TABLE game_rounds ALTER COLUMN sans TYPE text;
    END IF;

    IF to_regclass('public.tribunal_cases') IS NOT NULL THEN
        ALTER TABLE tribunal_cases ALTER COLUMN evidence TYPE text;
        ALTER TABLE tribunal_cases ALTER COLUMN penalty_summary TYPE text;
    END IF;

    IF to_regclass('public.tribunal_votes') IS NOT NULL THEN
        ALTER TABLE tribunal_votes ALTER COLUMN rationale TYPE text;
    END IF;

    IF to_regclass('public.auth_sessions') IS NOT NULL THEN
        ALTER TABLE auth_sessions ALTER COLUMN user_agent TYPE varchar(1024);
    END IF;

    IF to_regclass('public.account_links') IS NOT NULL THEN
        ALTER TABLE account_links ALTER COLUMN detail_value TYPE text;
    END IF;

    IF to_regclass('public.users') IS NOT NULL THEN
        ALTER TABLE users ALTER COLUMN avatar_url TYPE text;
        ALTER TABLE users ALTER COLUMN bio TYPE varchar(5000);
    END IF;

    IF to_regclass('public.collusion_findings') IS NOT NULL THEN
        ALTER TABLE collusion_findings ALTER COLUMN review_note TYPE text;
    END IF;

    IF to_regclass('public.collusion_addresses') IS NOT NULL THEN
        ALTER TABLE collusion_addresses ALTER COLUMN note TYPE text;
    END IF;

    IF to_regclass('public.complaints') IS NOT NULL THEN
        ALTER TABLE complaints ALTER COLUMN reason TYPE varchar(500);
    END IF;

    IF to_regclass('public.chat_reports') IS NOT NULL THEN
        ALTER TABLE chat_reports ALTER COLUMN reason TYPE varchar(500);
    END IF;

    IF to_regclass('public.tournaments') IS NOT NULL THEN
        ALTER TABLE tournaments ALTER COLUMN sponsor_logo_url TYPE varchar(512);
    END IF;

    IF to_regclass('public.device_tokens') IS NOT NULL THEN
        ALTER TABLE device_tokens ALTER COLUMN token TYPE varchar(512);
    END IF;
END $$;
