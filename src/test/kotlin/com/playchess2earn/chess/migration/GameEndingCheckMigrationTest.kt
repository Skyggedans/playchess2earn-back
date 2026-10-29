package com.playchess2earn.chess.migration

import com.playchess2earn.chess.game.GameConclusionReason
import com.playchess2earn.chess.game.GameStatus
import org.assertj.core.api.Assertions.assertThat
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.testcontainers.containers.PostgreSQLContainer
import java.sql.Connection
import java.sql.DriverManager

/**
 * The CHECK constraints on how a game ended, run against a real Postgres.
 *
 * `games.status` and `games.conclusion_reason` are both `@Enumerated(STRING)`,
 * and Hibernate writes each CHECK exactly once and never widens it — so a new
 * enum value without a migration makes every write of it fail. Invisible to
 * every other kind of test here, because the test profile builds the schema from
 * the entities with Flyway off: `ddl-auto` rebuilds the table with the current
 * constraint and happily accepts a value production would reject.
 *
 * `games` and `game_rounds` carry the same constraints and are widened together,
 * so both are asserted. The V51 FORFEIT widening shipped with no test at all,
 * which is the gap the status half of this file closes.
 *
 * Both assertions are written against `entries` rather than a hard-coded list on
 * purpose: adding a value without widening the constraint must break here. When
 * a new widening lands, move [migrate]'s target to it — the only edit this file
 * should ever need.
 */
class GameEndingCheckMigrationTest {
    private lateinit var connection: Connection

    @BeforeEach
    fun setUp() {
        connection = DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password)
        connection.autoCommit = true

        connection.createStatement().use { statement ->
            statement.execute("DROP TABLE IF EXISTS game_rounds CASCADE")
            statement.execute("DROP TABLE IF EXISTS games CASCADE")
            statement.execute("DROP TABLE IF EXISTS flyway_schema_history CASCADE")
        }
    }

    /**
     * Stands in for the Hibernate-managed tables, with the pre-FORFEIT status
     * CHECK and no conclusion_reason column. Only the columns the constraints and
     * the inserts touch — the migrations recreate the constraints wholesale, so
     * nothing else is load-bearing.
     *
     * Each constraint is written by exactly one migration, so each is exercised
     * over exactly its own version range rather than the whole chain: replaying
     * fifty unrelated migrations over stub tables only asserts that the stubs
     * were built wrongly.
     */
    private fun createLegacyTables() {
        val legacyStatuses =
            listOf(
                "WAITING_FOR_OPPONENT", "START", "PROGRESS", "FINISH", "TIMEOUT",
                "OFFER_DRAW", "DRAW", "RESIGN", "OFFER_REVERT_MOVE", "REVERT_MOVE",
                "OFFER_REMATCH", "CANCEL",
            ).joinToString(", ") { "'$it'" }

        connection.createStatement().use { statement ->
            statement.execute(
                """
                CREATE TABLE games (
                    id varchar(255) PRIMARY KEY,
                    status varchar(255),
                    CONSTRAINT games_status_check CHECK (status IN ($legacyStatuses))
                )
                """.trimIndent(),
            )
            statement.execute(
                """
                CREATE TABLE game_rounds (
                    game_id varchar(255) NOT NULL,
                    round_number integer NOT NULL,
                    status varchar(255),
                    PRIMARY KEY (game_id, round_number),
                    CONSTRAINT game_rounds_status_check CHECK (status IN ($legacyStatuses))
                )
                """.trimIndent(),
            )
        }

    }

    private fun migrate(
        from: String,
        to: String,
    ) {
        createLegacyTables()

        Flyway
            .configure()
            .dataSource(postgres.jdbcUrl, postgres.username, postgres.password)
            .locations("classpath:db/migration")
            .baselineVersion(from)
            .target(to)
            .load()
            .also { it.baseline() }
            .migrate()
    }

    /** V51 is the FORFEIT widening — the one that shipped without a test. */
    private fun migrateStatus() = migrate(from = "50", to = "51")

    /**
     * V116 added conclusion_reason and its constraint; V125 rewrote it with
     * NO_FIRST_MOVE (EG-492), V136 with TIMEOUT_INSUFFICIENT_MATERIAL (EG-533)
     * and V147 with CAPTURE_LOST (EG-639), each standing on its own like V116
     * did.
     */
    private fun migrateReason() = migrate(from = "146", to = "147")

    private var row = 0

    private fun insertStatus(
        table: String,
        status: String,
    ): Result<Unit> = insert(table, "status", status)

    private fun insertReason(
        table: String,
        reason: String?,
    ): Result<Unit> = insert(table, "conclusion_reason", reason)

    private fun insert(
        table: String,
        column: String,
        value: String?,
    ): Result<Unit> =
        runCatching {
            row++

            val literal = value?.let { "'$it'" } ?: "NULL"
            val sql =
                if (table == "games") {
                    "INSERT INTO games (id, $column) VALUES ('g$row', $literal)"
                } else {
                    "INSERT INTO game_rounds (game_id, round_number, $column) VALUES ('g$row', 1, $literal)"
                }

            connection.createStatement().use { it.execute(sql) }
        }

    @Test
    fun `every status the code can write survives the constraint on both tables`() {
        migrateStatus()

        listOf("games", "game_rounds").forEach { table ->
            val rejected = GameStatus.entries.filter { insertStatus(table, it.name).isFailure }

            assertThat(rejected)
                .`as`("statuses the widened CHECK on %s still rejects — every write of them would fail", table)
                .isEmpty()
        }
    }

    @Test
    fun `every conclusion reason the code can write survives the constraint on both tables`() {
        migrateReason()

        listOf("games", "game_rounds").forEach { table ->
            val rejected = GameConclusionReason.entries.filter { insertReason(table, it.name).isFailure }

            assertThat(rejected)
                .`as`("reasons the CHECK on %s rejects — the result screen would lose the ending", table)
                .isEmpty()
        }
    }

    @Test
    fun `a game lost to a lapsed capture survives the constraint on both tables`() {
        // The literal rather than the enum, so this reads red against the
        // CHECK V136 left before the value exists (EG-639, GR-PRES-17).
        migrateReason()

        listOf("games", "game_rounds").forEach { table ->
            assertThat(insertReason(table, "CAPTURE_LOST").isSuccess)
                .`as`("a game lost to a lapsed capture, written to %s", table)
                .isTrue()
        }
    }

    @Test
    fun `a game with no reason recorded is still allowed`() {
        migrateReason()

        // Every row written before V116, and every game still in progress.
        assertThat(insertReason("games", null).isSuccess).isTrue()
    }

    @Test
    fun `the constraints are still constraints`() {
        // A migration that dropped a CHECK and forgot to add it back would pass
        // every test above.
        migrateStatus()
        assertThat(insertStatus("games", "NOT_A_STATUS").isFailure).isTrue()

        setUp()
        migrateReason()
        assertThat(insertReason("games", "NOT_A_REASON").isFailure).isTrue()
    }

    companion object {
        private val postgres =
            PostgreSQLContainer("postgres:18-alpine")
                .withDatabaseName("gameendingmigration")
                .withUsername("postgres")
                .withPassword("postgres")
                .apply { start() }
    }
}
