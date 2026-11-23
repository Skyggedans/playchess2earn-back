-- The post-game recap, kept per round and language (EG-803).
--
-- game_analyses held one recap per round, narrative_text in narrative_lang, so
-- a public endpoint asked in English and then in Russian rewrote it on every
-- request, each one an Opus call. One row per (game, round, language) now,
-- and only the site's ten languages are ever written.
--
-- The row is also the single flight across replicas: a request that finds no
-- recap claims the key with INSERT ... ON CONFLICT DO UPDATE ... WHERE (status
-- GENERATING, its own claim_token, claimed_at), and only the request whose
-- statement counted a row calls the model. Every other request reads PENDING
-- and polls, as it does while the engine analysis runs. A claim older than the
-- call can take is taken over, so a replica that died mid-call blocks nothing
-- for long. READY rows are never claimed again.
--
-- No FK on game_id, as game_analyses has none: games are Hibernate-owned. A
-- new table the entity GameNarrative maps; ddl-auto alone would leave it to
-- Hibernate, which FreshDatabaseMigrationTest refuses.
CREATE TABLE IF NOT EXISTS game_narratives (
    game_id      varchar(255)                NOT NULL,
    round_number integer                     NOT NULL,
    lang         varchar(8)                  NOT NULL,
    status       varchar(16)                 NOT NULL,
    recap_text   text,
    claim_token  varchar(36),
    claimed_at   timestamp(6) with time zone,
    created_at   timestamp(6),
    updated_at   timestamp(6),
    CONSTRAINT game_narratives_pkey PRIMARY KEY (game_id, round_number, lang),
    CONSTRAINT game_narratives_status_check CHECK (status IN ('GENERATING', 'READY'))
);

-- The recaps already written move over, each under the site language its tag
-- belongs to (pt-BR is pt, zh-Hans is zh). One in a language the site is not
-- offered in is left behind: served as English it would be in the wrong
-- language. The old columns stay, no longer read or written.
DO $$
BEGIN
    IF to_regclass('public.game_analyses') IS NULL THEN
        RETURN;
    END IF;

    INSERT INTO game_narratives (game_id, round_number, lang, status, recap_text, created_at, updated_at)
    SELECT game_id, round_number, lang, 'READY', narrative_text, now(), now()
    FROM (
        SELECT game_id,
               round_number,
               narrative_text,
               lower(split_part(replace(btrim(narrative_lang), '_', '-'), '-', 1)) AS lang
        FROM game_analyses
        WHERE narrative_text IS NOT NULL
          AND btrim(narrative_text) <> ''
          AND narrative_lang IS NOT NULL
    ) recaps
    WHERE lang IN ('en', 'zh', 'es', 'ar', 'pt', 'id', 'fr', 'ja', 'ru', 'de')
    ON CONFLICT (game_id, round_number, lang) DO NOTHING;
END $$;
