-- Each player decides whether spectators may see them (EG-639): one switch,
-- "Spectators can see me", over their camera, microphone and screen together.
-- The client that publishes enforces it through LiveKit's track subscription
-- permissions; it never affects the opponent or the recording.
--
-- user_settings.show_to_spectators: off by default, and off for every player
-- already registered. The entity declares the column too, but ddl-auto cannot
-- add a NOT NULL column to a table that already has rows (the V41 precedent),
-- and Flyway runs before ddl-auto, so the migration adds it with its default.
--
-- Guarded and idempotent, like V145.

DO $$
BEGIN
    IF to_regclass('public.user_settings') IS NULL THEN
        RETURN;
    END IF;

    ALTER TABLE user_settings ADD COLUMN IF NOT EXISTS show_to_spectators BOOLEAN NOT NULL DEFAULT FALSE;
END $$;
