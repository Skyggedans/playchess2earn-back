-- When an account was last known to be connected.
--
-- Its own table rather than a column on `users`: it is written on every connect
-- and disconnect, and that churn on the `users` row would rewrite the row every
-- read path in the application touches. No foreign key to `users` for the same
-- reason the module has no dependency on it — this row is a fact about a
-- session, and a closed account's last sighting is not worth a cascade.
create table if not exists user_presence (
    user_id      bigint      not null primary key,
    last_seen_at timestamp   not null
);
