-- The playing title, taken from a linked chess site rather than self-declared.
--
-- Both lichess and chess.com publish it in the same response the verified
-- ratings come from, and both were already being read — the field was simply
-- not declared on our DTOs, so it arrived and was dropped. It carries exactly
-- the evidence the rating beside it does: the link had to be proven first.
--
-- On `users` as well as on the link row so that every surface holding a User —
-- the tournament leaderboard, the standings row — can show it without reaching
-- into the onboarding module.
--
-- Guarded like V47: Hibernate's ddl-auto=update also creates these.
ALTER TABLE users ADD COLUMN IF NOT EXISTS title VARCHAR(16);
ALTER TABLE linked_chess_accounts ADD COLUMN IF NOT EXISTS title VARCHAR(16);
