package com.playchess2earn.chess.migration

import org.assertj.core.api.Assertions.assertThat
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.testcontainers.containers.PostgreSQLContainer
import java.sql.Connection
import java.sql.DriverManager

/**
 * V76, run against a real Postgres.
 *
 * This migration exists to split `users.enabled` — which meant "account is
 * open" AND "e-mail is proven" at once — and to give `tokens` the kind and
 * expiry it never had. Both tables are created by ddl-auto, and **Flyway runs
 * before Hibernate**, so the migration cannot assume the entity change has
 * already added its columns: the first version of this file indexed
 * `tokens(user_id, type)` and died on `column "type" does not exist`, taking the
 * application down on boot.
 *
 * The load-bearing assertion is the backfill. If it silently no-ops, every
 * existing account has a null `email_confirmed_at` and NOBODY can sign in.
 *
 * Its own container rather than `PostgresRepositoryTest`: that harness runs with
 * `flyway.enabled: false` and lets Hibernate build the schema, so by
 * construction it can say nothing about a migration.
 */
class AuthHygieneMigrationTest {
    private lateinit var connection: Connection

    @BeforeEach
    fun setUp() {
        connection = DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password)
        connection.autoCommit = true

        connection.createStatement().use { statement ->
            statement.execute("DROP TABLE IF EXISTS tokens CASCADE")
            statement.execute("DROP TABLE IF EXISTS users CASCADE")
            statement.execute("DROP TABLE IF EXISTS flyway_schema_history CASCADE")
        }
    }

    /** The tables as they stand on a database created before this deploy. */
    private fun createLegacyTables() {
        connection.createStatement().use { statement ->
            statement.execute(
                """
                CREATE TABLE users (
                    id         bigint PRIMARY KEY,
                    email      varchar(255) NOT NULL,
                    nickname   varchar(255) NOT NULL,
                    enabled    boolean      NOT NULL,
                    created_at timestamp(6)
                )
                """.trimIndent(),
            )
            statement.execute(
                """
                CREATE TABLE tokens (
                    id         bigint PRIMARY KEY,
                    token      varchar(255) NOT NULL,
                    user_id    bigint       NOT NULL,
                    created_at timestamp(6)
                )
                """.trimIndent(),
            )
            statement.execute(
                """
                INSERT INTO users (id, email, nickname, enabled, created_at) VALUES
                    (1, 'confirmed@x.com', 'confirmed', true,  timestamp '2026-01-01 10:00:00'),
                    (2, 'pending@x.com',   'pending',   false, timestamp '2026-02-01 10:00:00')
                """.trimIndent(),
            )
            statement.execute(
                "INSERT INTO tokens (id, token, user_id, created_at) VALUES (1, 'tok', 1, now())",
            )
        }
    }

    private fun migrate() {
        val flyway =
            Flyway
                .configure()
                .dataSource(postgres.jdbcUrl, postgres.username, postgres.password)
                .locations("classpath:db/migration")
                .baselineVersion("75")
                .target("76")
                .load()

        flyway.baseline()
        flyway.migrate()
    }

    private fun <T> query(
        sql: String,
        read: (java.sql.ResultSet) -> T,
    ): T =
        connection.createStatement().use { statement ->
            statement.executeQuery(sql).use { rows ->
                rows.next()

                read(rows)
            }
        }

    @Test
    fun `it adds the columns itself rather than waiting for Hibernate`() {
        createLegacyTables()

        migrate()

        assertThat(
            query("SELECT count(*) FROM information_schema.columns WHERE table_name = 'users' AND column_name = 'email_confirmed_at'") {
                it.getInt(1)
            },
        ).isEqualTo(1)
        assertThat(
            query("SELECT count(*) FROM information_schema.columns WHERE table_name = 'tokens' AND column_name IN ('type', 'expires_at')") {
                it.getInt(1)
            },
        ).isEqualTo(2)
    }

    /**
     * The one that matters. `enabled` was the only proof of verification we ever
     * had; if this does not run, every account that worked yesterday is refused
     * at sign-in today.
     */
    @Test
    fun `an account that was usable before the deploy is confirmed after it`() {
        createLegacyTables()

        migrate()

        assertThat(
            query("SELECT email_confirmed_at FROM users WHERE id = 1") { it.getTimestamp(1) },
        ).isNotNull()
    }

    /**
     * `enabled = false` meant either "never confirmed" or "closed", and nothing
     * in the data tells them apart. Confirming the set would re-open every
     * deleted account.
     */
    @Test
    fun `an account that was already refused stays unconfirmed`() {
        createLegacyTables()

        migrate()

        assertThat(
            query("SELECT email_confirmed_at FROM users WHERE id = 2") { it.getTimestamp(1) },
        ).isNull()
    }

    /**
     * Confirm and reset tokens shared this table with nothing to tell them
     * apart, so any `type` we invented would be a coin flip — and guessing
     * "confirm" for a live reset link would let it verify an address.
     */
    @Test
    fun `tokens of unknowable kind are discarded rather than guessed at`() {
        createLegacyTables()

        migrate()

        assertThat(query("SELECT count(*) FROM tokens") { it.getInt(1) }).isZero()
    }

    @Test
    fun `running it twice changes nothing`() {
        createLegacyTables()

        migrate()

        connection.createStatement().use {
            it.execute("DELETE FROM flyway_schema_history WHERE version = '76'")
        }

        migrate()

        assertThat(
            query("SELECT email_confirmed_at FROM users WHERE id = 1") { it.getTimestamp(1) },
        ).isNotNull()
    }

    /** A fresh database has no tables yet; the migration must not blow up. */
    @Test
    fun `on an empty schema it is a no-op`() {
        migrate()

        assertThat(query("SELECT to_regclass('public.users') IS NULL") { it.getBoolean(1) }).isTrue()
    }

    companion object {
        private val postgres =
            PostgreSQLContainer("postgres:18-alpine")
                .withDatabaseName("authmigration")
                .withUsername("postgres")
                .withPassword("postgres")
                .apply { start() }
    }
}
