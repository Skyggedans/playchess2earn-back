-- The standing offer's id (EG-478).
--
-- An accept or a decline said only what it answered -- a draw, a takeback, a
-- rematch -- never which offer. Once that offer had been withdrawn or answered
-- and another one made, the board read as it did when the answer was sent, and
-- a late copy of the answer answered the new offer, which its sender had never
-- seen. Every offer now gets an id, framed as `oid` and named back by the
-- answer; an answer naming another offer is refused. NULL whenever no offer
-- stands -- GameService.saveGame keeps it so. VARCHAR(255), the type Hibernate
-- gives the entity's String.
--
-- Guarded like V125; on a fresh database the bootstrap callback has created
-- the table by now.
DO $$
BEGIN
    IF to_regclass('public.games') IS NOT NULL THEN
        ALTER TABLE games ADD COLUMN IF NOT EXISTS offer_id VARCHAR(255);
    END IF;
END $$;
