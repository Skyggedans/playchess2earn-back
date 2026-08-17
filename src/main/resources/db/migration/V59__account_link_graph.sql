-- The account-link graph: which accounts might be the same person, and why.
--
-- `detail_value` is NOT NULL DEFAULT '' rather than nullable because Postgres
-- treats NULLs as distinct inside a UNIQUE constraint, so a nullable column
-- would let the same edge be inserted repeatedly. The `user_a_id < user_b_id`
-- CHECK is what actually makes the pair symmetric — without it both directions
-- of one edge satisfy the unique constraint independently.
--
-- No CHECK on `source`, `kind` or `status`: all three are expected to gain
-- members, and ddl-auto only ever adds constraints, never widens them.
--
-- `detail_value` keeps the shared thing itself — the normalised address, the IP.
-- It is why an admin can see *why* two accounts were linked instead of being
-- handed a number, and it is also PII, which is why everything reading this
-- table is ADMIN-only.
CREATE TABLE IF NOT EXISTS account_links (
    id            BIGSERIAL PRIMARY KEY,
    user_a_id     BIGINT           NOT NULL,
    user_b_id     BIGINT           NOT NULL,
    source        VARCHAR(255)     NOT NULL,
    detail_value  VARCHAR(255)     NOT NULL DEFAULT '',
    weight        DOUBLE PRECISION NOT NULL DEFAULT 0,
    detail_degree INTEGER          NOT NULL DEFAULT 0,
    suppressed    BOOLEAN          NOT NULL DEFAULT FALSE,
    evidence      VARCHAR(255),
    first_seen_at TIMESTAMP,
    last_seen_at  TIMESTAMP,
    created_at    TIMESTAMP,
    updated_at    TIMESTAMP,
    CONSTRAINT uq_account_links UNIQUE (user_a_id, user_b_id, source, detail_value),
    CONSTRAINT account_links_order_check CHECK (user_a_id < user_b_id)
);

CREATE INDEX IF NOT EXISTS idx_account_links_a      ON account_links (user_a_id);
CREATE INDEX IF NOT EXISTS idx_account_links_b      ON account_links (user_b_id);
CREATE INDEX IF NOT EXISTS idx_account_links_detail ON account_links (source, detail_value);

-- Addresses the graph has an opinion about. Exists so that "why were these two
-- NOT linked?" has an answer on disk, so a lifetime degree can retroactively
-- invalidate an edge emitted when the address still looked personal, and so a
-- human can override the call in either direction via `note`.
CREATE TABLE IF NOT EXISTS collusion_addresses (
    id            BIGSERIAL PRIMARY KEY,
    network       VARCHAR(255) NOT NULL,
    kind          VARCHAR(255) NOT NULL,
    address       VARCHAR(128) NOT NULL,
    degree        INTEGER      NOT NULL DEFAULT 0,
    suppressed    BOOLEAN      NOT NULL DEFAULT FALSE,
    note          VARCHAR(255),
    first_seen_at TIMESTAMP,
    last_seen_at  TIMESTAMP,
    created_at    TIMESTAMP,
    updated_at    TIMESTAMP,
    CONSTRAINT uq_collusion_addresses UNIQUE (network, kind, address)
);

-- `cluster_key` is a hash of the sorted member ids, so an unchanged cluster
-- keeps one row across scans — which is also what lets an admin's verdict on it
-- survive the next rebuild.
CREATE TABLE IF NOT EXISTS account_link_clusters (
    id            BIGSERIAL PRIMARY KEY,
    cluster_key   VARCHAR(64)      NOT NULL,
    size          INTEGER          NOT NULL DEFAULT 0,
    top_weight    DOUBLE PRECISION,
    status        VARCHAR(255)     NOT NULL,
    model_version INTEGER          NOT NULL DEFAULT 0,
    created_at    TIMESTAMP,
    updated_at    TIMESTAMP,
    CONSTRAINT uq_account_link_clusters UNIQUE (cluster_key)
);

CREATE TABLE IF NOT EXISTS account_link_cluster_members (
    id         BIGSERIAL PRIMARY KEY,
    cluster_id BIGINT       NOT NULL,
    user_id    BIGINT       NOT NULL,
    nickname   VARCHAR(255),
    created_at TIMESTAMP,
    updated_at TIMESTAMP,
    CONSTRAINT uq_account_link_cluster_members UNIQUE (cluster_id, user_id)
);

CREATE INDEX IF NOT EXISTS idx_cluster_members_user
    ON account_link_cluster_members (user_id);
