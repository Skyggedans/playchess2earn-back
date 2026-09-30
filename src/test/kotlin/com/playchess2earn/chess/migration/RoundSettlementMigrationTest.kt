package com.playchess2earn.chess.migration

import org.assertj.core.api.Assertions.assertThat
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.testcontainers.containers.PostgreSQLContainer
import java.math.BigDecimal
import java.sql.Connection
import java.sql.DriverManager
import java.sql.ResultSet

/**
 * V123, run against a real Postgres.
 *
 * Until V123 a round's settlement lived only on `games`, and the rematch that
 * opens the next round clears those columns: a fair-play verdict delivered while
 * round 2 was being played found nothing to refund (EG-434). `game_rounds` now
 * keeps each round's own record, and the backfill gives it to the one round the
 * `games` row can still vouch for — the current one. Earlier rounds stay without
 * a record rather than being handed one the database no longer holds.
 *
 * Its own container rather than `PostgresRepositoryTest`, for the reason
 * `AuthHygieneMigrationTest` gives.
 */
class RoundSettlementMigrationTest {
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

    /** The two tables as they stand after V122, with one game of each kind. */
    private fun createTables() {
        connection.createStatement().use { statement ->
            statement.execute(
                """
                CREATE TABLE games (
                    id                   varchar(255) PRIMARY KEY,
                    current_round_number integer      NOT NULL,
                    stake_amount         numeric(38, 2),
                    rake_amount          numeric(38, 2),
                    settled              boolean,
                    settled_at           timestamp(6)
                )
                """.trimIndent(),
            )
            statement.execute(
                """
                CREATE TABLE game_rounds (
                    game_id varchar(255) NOT NULL,
                    number  integer      NOT NULL,
                    PRIMARY KEY (game_id, number)
                )
                """.trimIndent(),
            )
            statement.execute(
                """
                INSERT INTO games (id, current_round_number, stake_amount, rake_amount, settled, settled_at) VALUES
                    ('settledOnRound2', 2, 10.00, 0.50, true,  timestamp '2026-09-29 10:00:00'),
                    ('refused',         1, 10.00, 0.50, false, timestamp '2026-09-29 11:00:00'),
                    ('casual',          1, NULL,  NULL, NULL,  NULL),
                    ('rematchCleared',  2, NULL,  NULL, NULL,  NULL)
                """.trimIndent(),
            )
            statement.execute(
                """
                INSERT INTO game_rounds (game_id, number) VALUES
                    ('settledOnRound2', 1), ('settledOnRound2', 2),
                    ('refused', 1),
                    ('casual', 1),
                    ('rematchCleared', 1), ('rematchCleared', 2)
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
                .baselineVersion("122")
                .target("123")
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
                rows.next()

                read(rows)
            }
        }

    private fun roundStake(
        gameId: String,
        number: Int,
    ): BigDecimal? =
        query("SELECT stake_amount FROM game_rounds WHERE game_id = '$gameId' AND number = $number") {
            it.getBigDecimal(1)
        }

    @Test
    fun `the round a game settled on keeps what it settled for`() {
        createTables()

        migrate()

        val settled =
            query(
                """
                SELECT r.stake_amount, r.rake_amount, r.settled, r.settled_at = g.settled_at
                FROM game_rounds r JOIN games g ON g.id = r.game_id
                WHERE r.game_id = 'settledOnRound2' AND r.number = 2
                """.trimIndent(),
            ) { listOf(it.getBigDecimal(1), it.getBigDecimal(2), it.getBoolean(3), it.getBoolean(4)) }

        assertThat(settled).containsExactly(BigDecimal("10.00"), BigDecimal("0.50"), true, true)
    }

    @Test
    fun `a round whose ledger never moved keeps that too`() {
        createTables()

        migrate()

        assertThat(roundStake("refused", 1)).isEqualByComparingTo("10.00")
        assertThat(query("SELECT settled FROM game_rounds WHERE game_id = 'refused'") { it.getBoolean(1) }).isFalse()
    }

    @Test
    fun `earlier rounds are left without a record rather than given one`() {
        createTables()

        migrate()

        assertThat(roundStake("settledOnRound2", 1)).isNull()
    }

    @Test
    fun `a game with nothing settled gives its rounds nothing`() {
        createTables()

        migrate()

        assertThat(roundStake("casual", 1)).isNull()
        assertThat(roundStake("rematchCleared", 1)).isNull()
        assertThat(roundStake("rematchCleared", 2)).isNull()
    }

    /** A fresh database has no tables yet; the migration must not blow up. */
    @Test
    fun `on an empty schema it is a no-op`() {
        migrate()

        assertThat(query("SELECT to_regclass('public.game_rounds') IS NULL") { it.getBoolean(1) }).isTrue()
    }

    companion object {
        private val postgres =
            PostgreSQLContainer("postgres:18-alpine")
                .withDatabaseName("roundsettlement")
                .withUsername("postgres")
                .withPassword("postgres")
                .apply { start() }
    }
}
