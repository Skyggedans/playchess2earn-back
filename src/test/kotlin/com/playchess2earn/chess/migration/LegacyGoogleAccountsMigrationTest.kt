package com.playchess2earn.chess.migration

import org.assertj.core.api.Assertions.assertThat
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.testcontainers.containers.PostgreSQLContainer
import java.sql.Connection
import java.sql.DriverManager

/**
 * V118, run against a real Postgres.
 *
 * Until aa4df31 `createOauth2User` never set `enabled`, the entity defaulted it
 * to false, and nothing on the Google path ever read it -- so every Google
 * account opened before that commit sits at `enabled = false`, and V76 (which
 * could not tell such a row from a closed account) left its
 * `email_confirmed_at` null too. `CustomOAuth2UserService` now refuses a
 * disabled account, which without this backfill locks every one of those
 * players out for good: no password to fall back on, no link to resend.
 *
 * The load-bearing assertion is that the backfill runs; the guard-rail is that
 * it does NOT reach an account closed since the split, which is told apart by
 * the confirmation timestamp it got at creation.
 *
 * Its own container rather than `PostgresRepositoryTest`, for the reason
 * `AuthHygieneMigrationTest` gives.
 */
class LegacyGoogleAccountsMigrationTest {
    private lateinit var connection: Connection

    @BeforeEach
    fun setUp() {
        connection = DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password)
        connection.autoCommit = true

        connection.createStatement().use { statement ->
            statement.execute("DROP TABLE IF EXISTS users CASCADE")
            statement.execute("DROP TABLE IF EXISTS flyway_schema_history CASCADE")
        }
    }

    /** The table as it stands after V76, with one row of each kind. */
    private fun createTable() {
        connection.createStatement().use { statement ->
            statement.execute(
                """
                CREATE TABLE users (
                    id                 bigint PRIMARY KEY,
                    email              varchar(255) NOT NULL,
                    nickname           varchar(255) NOT NULL,
                    provider           varchar(255),
                    enabled            boolean      NOT NULL,
                    email_confirmed_at timestamp(6),
                    created_at         timestamp(6)
                )
                """.trimIndent(),
            )
            statement.execute(
                """
                INSERT INTO users (id, email, nickname, provider, enabled, email_confirmed_at, created_at) VALUES
                    (1, 'legacy@x.com',   'legacy',   'GOOGLE', false, NULL,                            timestamp '2026-06-01 10:00:00'),
                    (2, 'closed@x.com',   'closed',   'GOOGLE', false, timestamp '2026-09-01 10:00:00', timestamp '2026-09-01 10:00:00'),
                    (3, 'pending@x.com',  'pending',  'LOCAL',  false, NULL,                            timestamp '2026-06-01 10:00:00'),
                    (4, 'open@x.com',     'open',     'GOOGLE', true,  timestamp '2026-09-01 10:00:00', timestamp '2026-09-01 10:00:00')
                """.trimIndent(),
            )
        }
    }

    private fun migrate() {
        val flyway =
            Flyway
                .configure()
                .dataSource(postgres.jdbcUrl, postgres.username, postgres.password)
                .locations("classpath:db/migration")
                .baselineVersion("117")
                .target("118")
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

    private fun enabled(id: Int) = query("SELECT enabled FROM users WHERE id = $id") { it.getBoolean(1) }

    private fun confirmedAt(id: Int) = query("SELECT email_confirmed_at FROM users WHERE id = $id") { it.getTimestamp(1) }

    /**
     * The one that matters: the six players on prod (user 1 among them) who
     * sign in through Google today and would be told their account was closed
     * tomorrow.
     */
    @Test
    fun `a Google account the old sign-in never opened is opened and confirmed`() {
        createTable()

        migrate()

        assertThat(enabled(1)).isTrue()
        assertThat(confirmedAt(1)).isEqualTo(query("SELECT created_at FROM users WHERE id = 1") { it.getTimestamp(1) })
    }

    /**
     * Since the split a Google account is confirmed on arrival, so a disabled
     * one WITH a timestamp was closed on purpose. Reopening it would undo a
     * deletion.
     */
    @Test
    fun `a Google account closed since the split stays closed`() {
        createTable()

        migrate()

        assertThat(enabled(2)).isFalse()
    }

    /** A password sign-up that never confirmed is V76's business, not this one's. */
    @Test
    fun `a password account is left alone`() {
        createTable()

        migrate()

        assertThat(enabled(3)).isFalse()
        assertThat(confirmedAt(3)).isNull()
    }

    @Test
    fun `running it twice changes nothing`() {
        createTable()

        migrate()

        connection.createStatement().use {
            it.execute("DELETE FROM flyway_schema_history WHERE version = '118'")
        }

        migrate()

        assertThat(enabled(1)).isTrue()
        assertThat(enabled(2)).isFalse()
        assertThat(enabled(4)).isTrue()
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
                .withDatabaseName("legacygoogle")
                .withUsername("postgres")
                .withPassword("postgres")
                .apply { start() }
    }
}
