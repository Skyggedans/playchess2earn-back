-- A prize winner of a sponsored event may let its brand name them (EG-604):
-- sponsor_consents.purpose gains WINNER_BADGE (nickname, avatar and placing
-- on a winner badge) and NAME_IN_MEDIA (nickname and placing in the brand's
-- own posts and press). Neither is paid for and neither is a mission; the
-- row, the snapshotted wording and the withdrawal are the newsletter's.
--
-- V99 wrote the CHECK inline with NEWSLETTER alone, so Postgres named it
-- sponsor_consents_purpose_check, and Hibernate never widens a CHECK it did
-- not create. It is recreated here with the full current value set, under
-- the same name, so no narrower one is left beside it.
--
-- The unique key stays (user_id, sponsor_id, purpose): a consent is to a
-- brand, not to one campaign, and a re-grant rewrites the one row.
--
-- Guarded and idempotent, like V139 to V142. A rollback below V143 cannot
-- read the new purposes: deploy the back on every replica before the front.

DO $$
BEGIN
    IF to_regclass('public.sponsor_consents') IS NULL THEN
        RETURN;
    END IF;

    ALTER TABLE sponsor_consents DROP CONSTRAINT IF EXISTS sponsor_consents_purpose_check;

    ALTER TABLE sponsor_consents ADD CONSTRAINT sponsor_consents_purpose_check
        CHECK (purpose IN (
            'NEWSLETTER',
            'WINNER_BADGE',
            'NAME_IN_MEDIA'
        ));
END $$;
