-- The post-game coach's free allowance (EG-794): how many questions one player
-- asked on one UTC day. One row per player and day, opened by the first
-- question and bumped in place by the later ones through INSERT ... ON
-- CONFLICT DO UPDATE ... WHERE, which is also what refuses one past the limit.
--
-- No FK on user_id, as the other counters have none: a counter must never be
-- what stops an account from being removed. The id is IDENTITY, so no
-- sequence is needed.
--
-- A new table the entity CoachQuestionUsage maps; ddl-auto alone would leave
-- it to Hibernate, which FreshDatabaseMigrationTest refuses.
CREATE TABLE IF NOT EXISTS coach_question_usage (
    id         BIGSERIAL PRIMARY KEY,
    user_id    BIGINT    NOT NULL,
    day        DATE      NOT NULL,
    questions  INTEGER   NOT NULL DEFAULT 0,
    created_at TIMESTAMP,
    updated_at TIMESTAMP,
    CONSTRAINT uq_coach_question_usage UNIQUE (user_id, day)
);

-- The cached recaps were Gemini's, written from a prompt that named neither the
-- variant nor the engine's better moves (an Antichess game was told as a forced
-- mate). Forget them, so each is written again by Claude the next time it is
-- opened. The columns stay.
DO $$
BEGIN
    IF to_regclass('public.game_analyses') IS NULL THEN
        RETURN;
    END IF;

    UPDATE game_analyses
    SET narrative_text = NULL, narrative_lang = NULL
    WHERE narrative_text IS NOT NULL;
END $$;
