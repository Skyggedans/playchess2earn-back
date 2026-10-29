package com.playchess2earn.chess.migration

import org.assertj.core.api.Assertions.assertThat
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.testcontainers.containers.PostgreSQLContainer
import java.sql.Connection
import java.sql.DriverManager
import java.sql.ResultSet

/**
 * V148, run against a real Postgres: every player starts hidden from
 * spectators, those already registered included (EG-639).
 *
 * `user_settings` already has a row per player, and `ddl-auto` cannot add a
 * NOT NULL column to a table that has rows — the V41 precedent — so the
 * migration adds the switch with its default.
 *
 * Its own container rather than `PostgresRepositoryTest`, for the reason
 * `AuthHygieneMigrationTest` gives.
 */
class UserSettingsSpectatorsMigrationTest {
    private lateinit var connection: Connection

    @BeforeEach
    fun setUp() {
        connection = DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password)
        connection.autoCommit = true

        connection.createStatement().use { statement ->
            statement.execute("DROP TABLE IF EXISTS user_settings CASCADE")
            statement.execute("DROP TABLE IF EXISTS flyway_schema_history CASCADE")
        }
    }

    /**
     * The table as it stands before V148, with one player already registered.
     * Only the columns the migration and the inserts touch.
     */
    private fun createTable() {
        connection.createStatement().use { statement ->
            statement.execute(
                """
                CREATE TABLE user_settings (
                    id      bigint PRIMARY KEY,
                    user_id bigint NOT NULL UNIQUE
                )
                """.trimIndent(),
            )
            statement.execute("INSERT INTO user_settings (id, user_id) VALUES (1, 11)")
        }
    }

    private fun migrate() {
        val flyway =
            Flyway
                .configure()
                .dataSource(postgres.jdbcUrl, postgres.username, postgres.password)
                .locations("classpath:db/migration")
                .baselineVersion("147")
                .target("148")
                .load()

        flyway.baseline()
        flyway.migrate()
    }

    private fun <T> query(
        sql: String,
        read: (ResultSet) -> T,
    ): T =
        connection.createStatement().use { statement ->
            statement.executeQuery(sql).use { rows ->
                assertThat(rows.next()).`as`("a row for: %s", sql).isTrue()
                read(rows)
            }
        }

    private fun shownToSpectators(userId: Long): Boolean =
        query("SELECT show_to_spectators FROM user_settings WHERE user_id = $userId") { it.getBoolean(1) }

    @Test
    fun `every existing player starts hidden from spectators`() {
        createTable()

        migrate()

        assertThat(shownToSpectators(11)).isFalse()

        val (nullable, default) =
            query(
                """
                SELECT is_nullable, column_default FROM information_schema.columns
                WHERE table_name = 'user_settings' AND column_name = 'show_to_spectators'
                """.trimIndent(),
            ) { it.getString("is_nullable") to it.getString("column_default") }
        assertThat(nullable).isEqualTo("NO")
        assertThat(default).isEqualTo("false")

        // A row written without the switch, as every insert before the entity
        // knew it was.
        connection.createStatement().use { it.execute("INSERT INTO user_settings (id, user_id) VALUES (2, 22)") }
        assertThat(shownToSpectators(22)).isFalse()
    }

    @Test
    fun `a database with no settings table is left alone`() {
        // The guard every migration here carries: with no table there is
        // nothing to alter, and the run must still succeed.
        migrate()

        assertThat(query("SELECT to_regclass('public.user_settings') IS NULL") { it.getBoolean(1) }).isTrue()
    }

    companion object {
        private val postgres =
            PostgreSQLContainer("postgres:18-alpine")
                .withDatabaseName("usersettingsspectators")
                .withUsername("postgres")
                .withPassword("postgres")
                .apply { start() }
    }
}
