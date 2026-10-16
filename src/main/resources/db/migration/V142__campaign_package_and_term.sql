-- A campaign records the package it was bought on, and when its term ends
-- (EG-606). The package sets the launch floor (prize boosts plus missions);
-- a package with a term (Series Partner: 30 days) sets ends_at at launch, after
-- which the campaign takes no events and closes once the ones it has settle.
--
-- sponsor_campaigns.package_id: the package id from the catalog (`event`,
-- `series`, ...), written at create and never changed. Nullable: no campaign
-- before this one recorded a package, and a campaign may be opened without one.
--
-- sponsor_campaigns.ends_at: TIMESTAMP, not timestamptz, like funded_at and
-- settled_at beside it; the entity maps all three as java.util.Date. Null for a
-- campaign whose package has no term, which keeps closing on its last receipt.
--
-- Nothing is backfilled: an existing campaign has neither a package nor a term,
-- and keeps the rules it was launched under. The entity declares both columns
-- too; Flyway runs before ddl-auto, so the migration adds them.
--
-- Guarded and idempotent, like V139 to V141.

DO $$
BEGIN
    IF to_regclass('public.sponsor_campaigns') IS NULL THEN
        RETURN;
    END IF;

    ALTER TABLE sponsor_campaigns ADD COLUMN IF NOT EXISTS package_id VARCHAR(32) NULL;
    ALTER TABLE sponsor_campaigns ADD COLUMN IF NOT EXISTS ends_at TIMESTAMP NULL;
END $$;
