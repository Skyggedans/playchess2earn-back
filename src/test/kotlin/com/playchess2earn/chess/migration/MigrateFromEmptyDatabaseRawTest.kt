package com.playchess2earn.chess.migration

import com.playchess2earn.chess.migration.support.MigrationDeclaredObjects
import com.playchess2earn.chess.migration.support.SchemaSnapshot
import org.assertj.core.api.Assertions.assertThat
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.testcontainers.containers.PostgreSQLContainer
import java.sql.Connection
import java.sql.DriverManager
import java.util.concurrent.TimeUnit
import kotlin.io.path.toPath

/**
 * The whole migration chain, run against an EMPTY Postgres — the database a
 * fresh production host starts with.
 *
 * Nothing else in the suite exercises this path. The slice tests baseline at
 * some V(N) over a hand-made table and run one migration; the repository tests
 * let Hibernate build the schema with Flyway off. Both were chosen because, for
 * most of this project's life, pointing Flyway at an empty database died at
 * V12 on `relation "users" does not exist`: the ten base tables (`users`,
 * `games`, `moves`, `lobby`, `chat_messages`, `notifications`, `tokens`,
 * `user_roles`, `game_recording`, `complaints`) were only ever created by
 * `ddl-auto: update`, which Spring Boot runs AFTER Flyway.
 *
 * Its own container, like the other migration tests: the shared harness runs
 * with Flyway off, and this one needs a database nobody else has touched.
 *
 * Raw Flyway rather than the Boot slice on purpose — it is the same API the 18
 * slice tests use, so it also proves the bootstrap is discovered by
 * `Flyway.configure().locations("classpath:db/migration")` and not only by
 * Spring's auto-configuration.
 */
@Timeout(value = 5, unit = TimeUnit.MINUTES)
class MigrateFromEmptyDatabaseRawTest {
    private lateinit var connection: Connection

    @BeforeEach
    fun setUp() {
        connection = DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password)
        connection.autoCommit = true

        // Every test starts from nothing: no tables, no history, no sequences.
        connection.createStatement().use { statement ->
            statement.execute("DROP SCHEMA public CASCADE")
            statement.execute("CREATE SCHEMA public")
        }
    }

    /**
     * Configured the way production is (`application.yml`): baseline on
     * migrate at version 0, and the PostgreSQL advisory lock taken outside a
     * transaction — V56 builds its indexes CONCURRENTLY and deadlocks against
     * Flyway's own idle-in-transaction lock connection otherwise. That hang is
     * why this class carries a [Timeout] instead of trusting the run to end.
     */
    private fun flyway(): Flyway =
        Flyway
            .configure()
            .dataSource(postgres.jdbcUrl, postgres.username, postgres.password)
            .locations("classpath:db/migration")
            .baselineOnMigrate(true)
            .baselineVersion("0")
            .configuration(mapOf("flyway.postgresql.transactional.lock" to "false"))
            .load()

    private fun appliedVersions(): List<String> =
        connection.createStatement().use { statement ->
            statement
                .executeQuery(
                    "SELECT version FROM flyway_schema_history WHERE success ORDER BY installed_rank",
                ).use { rows -> generateSequence { if (rows.next()) rows.getString(1) else null }.toList() }
        }

    private fun history(): List<Triple<String?, String, Boolean>> =
        connection.createStatement().use { statement ->
            statement
                .executeQuery("SELECT version, type, success FROM flyway_schema_history ORDER BY installed_rank")
                .use { rows ->
                    generateSequence {
                        if (rows.next()) Triple(rows.getString(1), rows.getString(2), rows.getBoolean(3)) else null
                    }.toList()
                }
        }

    /**
     * What a sibling replica leaves behind after its callback and before its
     * first migration: the history table (Flyway creates it before any
     * callback fires — a migrate over a location with no migrations does only
     * that) and the ten tables.
     */
    private fun bootstrapByHand() {
        Flyway
            .configure()
            .dataSource(postgres.jdbcUrl, postgres.username, postgres.password)
            .locations("classpath:db/nowhere")
            .load()
            .migrate()

        val script =
            javaClass.classLoader
                .getResource("db/migration/beforeMigrate__bootstrap_hibernate_owned_tables.sql")!!
                .toURI()
                .toPath()
                .toFile()
                .readText()

        connection.createStatement().use { statement -> statement.execute(script) }
    }

    @Test
    fun `the whole chain builds the schema from an empty database`() {
        // THE test. Before the bootstrap callback existed this died at V12:
        // `relation "users" does not exist`, the transaction rolled back, and
        // a production container with `restart: always` looped on it forever.
        flyway().migrate()

        assertThat(appliedVersions()).isEqualTo((1..138).map { it.toString() })
    }

    @Test
    fun `the history is the same one production has - no baseline row, V56 recorded as JDBC`() {
        // Bootstrapping before V1 rather than baselining after Hibernate is
        // what keeps a fresh database's history identical to production's:
        // rank 1 is V1, not `<< Flyway Baseline >>`, and nothing is skipped.
        flyway().migrate()

        val rows = history()

        assertThat(rows.first().first).isEqualTo("1")
        assertThat(rows.map { it.second }).doesNotContain("BASELINE")
        assertThat(rows.single { it.first == "56" }.second).isEqualTo("JDBC")
        assertThat(rows).allSatisfy { assertThat(it.third).isTrue() }
        assertThat(flyway().info().pending()).isEmpty()
    }

    @Test
    fun `every index and constraint a migration declares exists afterwards`() {
        // The quiet failure this guards against. 27 migrations are guarded on
        // the Hibernate-owned tables and skip without a word when the table is
        // not there yet; a database that ran Flyway before Hibernate reports
        // V1..V133 applied and lacks idx_games_settled_at, the lobby indexes,
        // the chat-message indexes and the CHECK rewrites. Only the names
        // themselves tell the two apart.
        flyway().migrate()

        val declared = MigrationDeclaredObjects.names()

        assertThat(declared).containsAll(MigrationDeclaredObjects.SENTINELS)
        assertThat(SchemaSnapshot.objectNames(connection)).containsAll(declared)
    }

    @Test
    fun `running it again changes nothing`() {
        // The production code path: every boot of every replica calls migrate().
        flyway().migrate()

        val first = SchemaSnapshot.of(connection)
        val rows = history().size

        val second = flyway().migrate()

        assertThat(second.migrationsExecuted).isZero()
        assertThat(SchemaSnapshot.of(connection)).isEqualTo(first)
        assertThat(history()).hasSize(rows)
    }

    @Test
    fun `a replica that lost the race finds the tables and still reaches V133`() {
        // Two replicas boot together in production. The one that took the
        // advisory lock second finds `users` already there, returns, and runs
        // (or finds applied) the same V1..V133 — with no baseline row, because
        // the history table was created before either callback fired.
        bootstrapByHand()

        flyway().migrate()

        assertThat(appliedVersions()).isEqualTo((1..138).map { it.toString() })
        assertThat(history().map { it.second }).doesNotContain("BASELINE")
    }

    @Test
    fun `the bootstrap is a callback, not a migration`() {
        // Nothing below V1 is resolved: the script is never versioned, never
        // checksummed, never in the history — which is what lets it exist next
        // to a production database it must never touch.
        val resolved = flyway().info().all().map { it.version.version }

        assertThat(resolved).isEqualTo((1..138).map { it.toString() })
    }

    companion object {
        private val postgres =
            PostgreSQLContainer("postgres:18-alpine")
                .withDatabaseName("fresh")
                .withUsername("postgres")
                .withPassword("postgres")
                .apply { start() }
    }
}
