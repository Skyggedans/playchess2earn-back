-- One account per mailbox, whatever case the address was typed in (EG-427).
--
-- users.email was unique only as typed. A player who signed up as
-- `Moykine@gmail.com` with a password and later pressed the Google button --
-- Google reports the address lower-cased -- got a second account with its own
-- balance, rating and history instead of the first one linked. Sign-up now
-- stores the address lower-cased and every lookup compares lower(email)
-- (UserRepository.findByEmailIgnoringCase); this index makes the database hold
-- the same line, and serves those lookups.
--
-- Rows already stored in mixed case are left as they are: the lookups find
-- them either way, and the index covers them as they stand.
--
-- Two rows that differ only by case make the index impossible. They are two
-- accounts, each with its own money and games, and which one survives is not a
-- migration's call -- so it stops and says so, and changes nothing. To find
-- them:
--   SELECT lower(email), array_agg(id ORDER BY id) FROM users
--   GROUP BY lower(email) HAVING count(*) > 1;
--
-- Guarded like V115, for a test slice baselined over a schema without users;
-- on a fresh database the bootstrap callback has created the table by now.
DO $$
DECLARE
    clashes integer;
BEGIN
    IF to_regclass('public.users') IS NOT NULL THEN
        SELECT count(*) INTO clashes
        FROM (SELECT 1 FROM users GROUP BY lower(email) HAVING count(*) > 1) AS clash;

        IF clashes > 0 THEN
            RAISE EXCEPTION 'V124: % address(es) in users.email differ only by case; merge or rename those accounts before lower(email) can be unique (EG-427)', clashes;
        END IF;

        CREATE UNIQUE INDEX IF NOT EXISTS uq_users_email_lower ON users (lower(email));
    END IF;
END $$;
