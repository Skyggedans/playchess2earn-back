package com.playchess2earn.chess.migration

import org.assertj.core.api.Assertions.assertThat
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.testcontainers.containers.PostgreSQLContainer
import java.sql.Connection
import java.sql.DriverManager

/**
 * V130, run against a real Postgres (EG-529).
 *
 * A round's engine pass is now claimed: the row goes to RUNNING with the
 * claiming replica and the time. Flyway runs before Hibernate, so the columns
 * are the migration's to add, and a `status` CHECK written by Hibernate before
 * RUNNING existed would refuse every claim, silently, from a pool thread.
 * Production carries no CHECK on the column at all (V7 created the table);
 * either way the migration leaves the same one behind.
 */
class GameAnalysisClaimMigrationTest {
    private lateinit var connection: Connection

    @BeforeEach
    fun setUp() {
        connection = DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password)
        connection.autoCommit = true

        connection.createStatement().use { statement ->
            statement.execute("DROP TABLE IF EXISTS game_analyses CASCADE")
            statement.execute("DROP TABLE IF EXISTS flyway_schema_history CASCADE")
        }
    }

    /** The table as V7 and V52 left it; [check] adds the CHECK Hibernate writes when it creates the table. */
    private fun createLegacyTable(check: Boolean) {
        val constraint =
            if (check) ", CONSTRAINT game_analyses_status_check CHECK (status IN ('PENDING', 'READY', 'FAILED'))" else ""

        connection.createStatement().use { statement ->
            statement.execute(
                """
                CREATE TABLE game_analyses (
                    game_id      varchar(255) NOT NULL,
                    round_number integer      NOT NULL,
                    status       varchar(32)  NOT NULL,
                    attempts     integer      NOT NULL DEFAULT 0,
                    source       varchar(255),
                    PRIMARY KEY (game_id, round_number)
                    $constraint
                )
                """.trimIndent(),
            )
            statement.execute("INSERT INTO game_analyses (game_id, round_number, status) VALUES ('ready', 1, 'READY')")
        }
    }

    private fun migrate() {
        val flyway =
            Flyway
                .configure()
                .dataSource(postgres.jdbcUrl, postgres.username, postgres.password)
                .locations("classpath:db/migration")
                .baselineVersion("129")
                .target("130")
                .load()

        flyway.baseline()
        flyway.migrate()
    }

    private fun claim(status: String): Result<Unit> =
        runCatching {
            connection
                .prepareStatement(
                    "INSERT INTO game_analyses (game_id, round_number, status, claimed_at, claimed_by) VALUES (?, 1, ?, now(), 'replica-a')",
                ).use { statement ->
                    statement.setString(1, "g-$status")
                    statement.setString(2, status)
                    statement.executeUpdate()
                }
        }

    @Test
    fun `before it runs, a round cannot be claimed`() {
        createLegacyTable(check = true)

        assertThat(claim("RUNNING").isFailure).isTrue()
    }

    @Test
    fun `a table Hibernate created with the old CHECK admits a claim`() {
        createLegacyTable(check = true)

        migrate()

        for (status in listOf("PENDING", "RUNNING", "READY", "FAILED")) {
            assertThat(claim(status).isSuccess).describedAs("a %s row", status).isTrue()
        }
    }

    @Test
    fun `production's table, with no CHECK, admits a claim and gains the CHECK`() {
        createLegacyTable(check = false)

        migrate()

        assertThat(claim("RUNNING").isSuccess).isTrue()
        assertThat(claim("BOGUS").isFailure).isTrue()
    }

    @Test
    fun `it still rejects a status that is not in the enum`() {
        createLegacyTable(check = true)

        migrate()

        assertThat(claim("BOGUS").isFailure).isTrue()
    }

    @Test
    fun `existing rows are kept as they were`() {
        createLegacyTable(check = false)

        migrate()

        val row =
            connection.createStatement().use { statement ->
                statement.executeQuery("SELECT status, claimed_at, claimed_by FROM game_analyses WHERE game_id = 'ready'").use {
                    it.next()
                    Triple(it.getString(1), it.getObject(2), it.getObject(3))
                }
            }

        assertThat(row).isEqualTo(Triple("READY", null, null))
    }

    @Test
    fun `a missing table is skipped rather than failing the migration`() {
        migrate()

        assertThat(
            connection.createStatement().use { statement ->
                statement.executeQuery("SELECT to_regclass('public.game_analyses') IS NULL").use { rows ->
                    rows.next()
                    rows.getBoolean(1)
                }
            },
        ).isTrue()
    }

    companion object {
        private val postgres =
            PostgreSQLContainer("postgres:18-alpine")
                .withDatabaseName("claimmigration")
                .withUsername("postgres")
                .withPassword("postgres")
                .apply { start() }
    }
}
