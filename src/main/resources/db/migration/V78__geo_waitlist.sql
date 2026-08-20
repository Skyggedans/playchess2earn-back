-- "Tell me when you launch in my region", captured on the jurisdiction wall.
--
-- Created by ddl-auto like every other entity table; this adds the unique index
-- ddl-auto will not, and that index is the whole point: it turns a double-click
-- into a no-op instead of a duplicate row, and it is what the service relies on
-- to make a repeat submit idempotent.
--
-- No FK, so nothing to guard on: a waitlist entry belongs to somebody who has no
-- account and, for now, cannot have one.
CREATE TABLE IF NOT EXISTS geo_waitlist (
    id           bigint      PRIMARY KEY,
    email        varchar(255) NOT NULL,
    country_code varchar(2),
    created_at   timestamp(6),
    updated_at   timestamp(6)
);

CREATE UNIQUE INDEX IF NOT EXISTS uq_geo_waitlist ON geo_waitlist (email, country_code);
