package com.playchess2earn.chess.migration

import org.assertj.core.api.Assertions.assertThat
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.testcontainers.containers.PostgreSQLContainer
import java.sql.Connection
import java.sql.DriverManager

/**
 * V67, run against a real Postgres.
 *
 * The drift it repairs only shows itself on the *first write after* a table's
 * rows and its Hibernate generator have diverged — which is why a table can look
 * healthy for months and then fail every insert. Reproduced here directly:
 * a table with rows and a sequence left behind them.
 */
class IdSequenceDriftMigrationTest {
    private lateinit var connection: Connection

    @BeforeEach
    fun setUp() {
        connection = DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password)
        connection.autoCommit = true

        connection.createStatement().use { statement ->
            statement.execute("DROP TABLE IF EXISTS drifted, healthy, no_id CASCADE")
            statement.execute("DROP SEQUENCE IF EXISTS drifted_seq, healthy_seq, no_id_seq, orphan_seq")
            statement.execute("DROP TABLE IF EXISTS flyway_schema_history CASCADE")
        }
    }

    private fun exec(vararg statements: String) {
        connection.createStatement().use { statement ->
            statements.forEach(statement::execute)
        }
    }

    private fun value(sql: String): Long =
        connection.createStatement().use { statement ->
            statement.executeQuery(sql).use { rows ->
                rows.next()
                rows.getLong(1)
            }
        }

    private fun migrate() {
        val flyway =
            Flyway
                .configure()
                .dataSource(postgres.jdbcUrl, postgres.username, postgres.password)
                .locations("classpath:db/migration")
                .baselineVersion("66")
                .target("67")
                .load()

        flyway.baseline()
        flyway.migrate()
    }

    @Test
    fun `a sequence left behind its table is advanced past the last row`() {
        // The tribunal_cases shape: rows up to 104, generator sitting at 1.
        exec(
            "CREATE TABLE drifted (id bigint PRIMARY KEY)",
            "CREATE SEQUENCE drifted_seq INCREMENT BY 50 START WITH 1",
            "INSERT INTO drifted (id) VALUES (1), (2), (104)",
        )

        assertThat(value("SELECT last_value FROM drifted_seq")).isLessThanOrEqualTo(104)

        migrate()

        // Strictly above the data, so the next allocation cannot collide.
        assertThat(value("SELECT last_value FROM drifted_seq")).isGreaterThanOrEqualTo(104)
        assertThat(value("SELECT nextval('drifted_seq')")).isGreaterThan(104)
    }

    @Test
    fun `a healthy sequence is left exactly as it was`() {
        // Idempotence is the whole safety story here: this runs across every
        // table in the schema, and must be a no-op wherever nothing is wrong.
        exec(
            "CREATE TABLE healthy (id bigint PRIMARY KEY)",
            "CREATE SEQUENCE healthy_seq INCREMENT BY 50 START WITH 1",
            "INSERT INTO healthy (id) VALUES (1), (2)",
            "SELECT setval('healthy_seq', 500)",
        )

        migrate()

        assertThat(value("SELECT last_value FROM healthy_seq")).isEqualTo(500)
    }

    @Test
    fun `an empty table is left alone`() {
        exec(
            "CREATE TABLE drifted (id bigint PRIMARY KEY)",
            "CREATE SEQUENCE drifted_seq INCREMENT BY 50 START WITH 1",
        )

        migrate()

        assertThat(value("SELECT last_value FROM drifted_seq")).isEqualTo(1)
    }

    @Test
    fun `a sequence whose table does not exist is skipped rather than failing`() {
        // Flyway runs before ddl-auto creates anything, so an orphan is normal.
        exec("CREATE SEQUENCE orphan_seq INCREMENT BY 50")

        migrate()

        assertThat(value("SELECT last_value FROM orphan_seq")).isEqualTo(1)
    }

    @Test
    fun `a table without an integer id is skipped`() {
        exec(
            "CREATE TABLE no_id (key varchar(32) PRIMARY KEY)",
            "CREATE SEQUENCE no_id_seq INCREMENT BY 50",
        )

        migrate()

        assertThat(value("SELECT last_value FROM no_id_seq")).isEqualTo(1)
    }

    @Test
    fun `running it twice changes nothing further`() {
        exec(
            "CREATE TABLE drifted (id bigint PRIMARY KEY)",
            "CREATE SEQUENCE drifted_seq INCREMENT BY 50 START WITH 1",
            "INSERT INTO drifted (id) VALUES (104)",
        )

        migrate()

        val first = value("SELECT last_value FROM drifted_seq")

        connection.createStatement().use { it.execute("DROP TABLE flyway_schema_history") }
        migrate()

        assertThat(value("SELECT last_value FROM drifted_seq")).isEqualTo(first)
    }

    companion object {
        private val postgres =
            PostgreSQLContainer("postgres:18-alpine")
                .withDatabaseName("seqmigration")
                .withUsername("postgres")
                .withPassword("postgres")
                .apply { start() }
    }
}
