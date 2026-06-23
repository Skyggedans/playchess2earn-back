-- Per-game ELO rating change for each side, settled when a rated game finishes.
-- Columns are also created by Hibernate (ddl-auto=update); guarded + idempotent.
DO $$
BEGIN
    IF to_regclass('public.games') IS NOT NULL THEN
        ALTER TABLE games ADD COLUMN IF NOT EXISTS white_rating_delta INTEGER;
        ALTER TABLE games ADD COLUMN IF NOT EXISTS black_rating_delta INTEGER;
    END IF;
END $$;
