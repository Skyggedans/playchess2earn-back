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
 * V128, run against a real Postgres.
 *
 * Until V128 a round had no players of its own: whoever played white in it was
 * read from the lobby or from the game's current nicknames, which holds only
 * while the colours of a series never change. Every rematch swaps them now
 * (EG-501), so each round keeps its own seats, and the backfill gives every
 * existing round the seats its lobby holds — before this release they were the
 * seats of every round of the series.
 *
 * Its own container rather than `PostgresRepositoryTest`, for the reason
 * `AuthHygieneMigrationTest` gives.
 */
class RoundSeatsMigrationTest {
    private lateinit var connection: Connection

    @BeforeEach
    fun setUp() {
        connection = DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password)
        connection.autoCommit = true

        connection.createStatement().use { statement ->
            statement.execute("DROP TABLE IF EXISTS game_rounds CASCADE")
            statement.execute("DROP TABLE IF EXISTS games CASCADE")
            statement.execute("DROP TABLE IF EXISTS lobby CASCADE")
            statement.execute("DROP TABLE IF EXISTS tribunal_cases CASCADE")
            statement.execute("DROP TABLE IF EXISTS fairplay_refunds CASCADE")
            statement.execute("DROP TABLE IF EXISTS flyway_schema_history CASCADE")
        }
    }

    /** The tables as they stand after V127, with a two-round series and a single board. */
    private fun createTables() {
        connection.createStatement().use { statement ->
            statement.execute(
                """
                CREATE TABLE lobby (
                    id              varchar(255) PRIMARY KEY,
                    white_player_id bigint,
                    black_player_id bigint
                )
                """.trimIndent(),
            )
            statement.execute(
                """
                CREATE TABLE games (
                    id                    varchar(255) PRIMARY KEY,
                    white_player_nickname varchar(255),
                    black_player_nickname varchar(255)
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
            statement.execute("CREATE TABLE tribunal_cases (id bigint PRIMARY KEY)")
            statement.execute("CREATE TABLE fairplay_refunds (id bigint PRIMARY KEY)")
            statement.execute(
                """
                INSERT INTO lobby (id, white_player_id, black_player_id) VALUES
                    ('series', 11, 22),
                    ('single', 33, 11)
                """.trimIndent(),
            )
            statement.execute(
                """
                INSERT INTO games (id, white_player_nickname, black_player_nickname) VALUES
                    ('series', 'alice', 'bob'),
                    ('single', 'carol', 'alice')
                """.trimIndent(),
            )
            statement.execute(
                """
                INSERT INTO game_rounds (game_id, number) VALUES
                    ('series', 1), ('series', 2),
                    ('single', 1)
                """.trimIndent(),
            )
            statement.execute("INSERT INTO tribunal_cases (id) VALUES (1)")
            statement.execute("INSERT INTO fairplay_refunds (id) VALUES (1)")
        }
    }

    private fun migrate() {
        val flyway =
            Flyway
                .configure()
                .dataSource(postgres.jdbcUrl, postgres.username, postgres.password)
                .locations("classpath:db/migration")
                .baselineVersion("127")
                .target("128")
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

    private fun seats(
        gameId: String,
        number: Int,
    ): List<Any?> =
        query(
            """
            SELECT white_player_id, black_player_id, white_player_nickname, black_player_nickname
            FROM game_rounds WHERE game_id = '$gameId' AND number = $number
            """.trimIndent(),
        ) { listOf(it.getObject(1), it.getObject(2), it.getString(3), it.getString(4)) }

    @Test
    fun `every round is seated as its lobby is`() {
        createTables()

        migrate()

        assertThat(seats("series", 1)).containsExactly(11L, 22L, "alice", "bob")
        assertThat(seats("series", 2)).containsExactly(11L, 22L, "alice", "bob")
        assertThat(seats("single", 1)).containsExactly(33L, 11L, "carol", "alice")
    }

    @Test
    fun `a round already seated keeps its seats`() {
        createTables()

        // A build with the columns already in place wrote round 2 swapped; the
        // backfill only fills a round that has no seats at all.
        connection.createStatement().use { statement ->
            statement.execute(
                """
                ALTER TABLE game_rounds
                    ADD COLUMN white_player_id bigint, ADD COLUMN black_player_id bigint,
                    ADD COLUMN white_player_nickname varchar(255), ADD COLUMN black_player_nickname varchar(255)
                """.trimIndent(),
            )
            statement.execute(
                """
                UPDATE game_rounds
                SET white_player_id = 22, black_player_id = 11,
                    white_player_nickname = 'bob', black_player_nickname = 'alice'
                WHERE game_id = 'series' AND number = 2
                """.trimIndent(),
            )
        }

        migrate()

        assertThat(seats("series", 1)).containsExactly(11L, 22L, "alice", "bob")
        assertThat(seats("series", 2)).containsExactly(22L, 11L, "bob", "alice")
    }

    @Test
    fun `every round starts counted`() {
        createTables()

        migrate()

        assertThat(query("SELECT count(*) FROM game_rounds WHERE annulled_by_case_id IS NOT NULL") { it.getInt(1) })
            .isZero()
    }

    @Test
    fun `a case and a refund each get a round, empty for those already on record`() {
        createTables()

        migrate()

        assertThat(query("SELECT round_number FROM tribunal_cases WHERE id = 1") { it.getObject(1) }).isNull()
        assertThat(query("SELECT round_number FROM fairplay_refunds WHERE id = 1") { it.getObject(1) }).isNull()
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
                .withDatabaseName("roundseats")
                .withUsername("postgres")
                .withPassword("postgres")
                .apply { start() }
    }
}
