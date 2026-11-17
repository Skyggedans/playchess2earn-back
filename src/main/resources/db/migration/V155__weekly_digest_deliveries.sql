-- The last ISO week each player's weekly digest went out for (EG-765). One
-- row per player, moved forward by an insert-or-advance that never moves it
-- back, so the digest goes out once a week however often its job runs.
--
-- week_start is the Monday (UTC) the reported week began on. No FK on
-- user_id, for the reason user_blocks has none: a delivery record must never
-- be what stops an account from being deleted.
--
-- A new table the entity WeeklyDigestDelivery maps; ddl-auto alone would leave
-- it to Hibernate, which FreshDatabaseMigrationTest refuses.
CREATE TABLE IF NOT EXISTS weekly_digest_deliveries (
    user_id    BIGINT PRIMARY KEY,
    week_start DATE NOT NULL,
    sent_at    TIMESTAMP NOT NULL
);
