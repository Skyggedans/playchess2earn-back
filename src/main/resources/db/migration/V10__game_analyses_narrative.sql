-- AI-written narrative recap cached alongside the per-round engine analysis.
-- `narrative_lang` records the language it was generated in so a request in a
-- different locale regenerates rather than serving the wrong language.
ALTER TABLE game_analyses
    ADD COLUMN IF NOT EXISTS narrative_text TEXT,
    ADD COLUMN IF NOT EXISTS narrative_lang VARCHAR(8);
