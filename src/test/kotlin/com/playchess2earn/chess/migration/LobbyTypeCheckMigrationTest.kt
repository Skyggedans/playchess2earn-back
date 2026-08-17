package com.playchess2earn.chess.migration

import org.assertj.core.api.Assertions.assertThat
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.testcontainers.containers.PostgreSQLContainer
import java.sql.Connection
import java.sql.DriverManager

/**
 * V65, run against a real Postgres.
 *
 * The same defect as V62 one table over, and a worse consequence: the arena
 * opens every pairing by inserting a `lobby` row of type TOURNAMENT, so on a
 * database created before that enum value existed *no arena can pair anybody*.
 * The tick fails once a second and the tournament sits at "in progress" forever.
 */
class LobbyTypeCheckMigrationTest {
    private lateinit var connection: Connection

    @BeforeEach
    fun setUp() {
        connection = DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password)
        connection.autoCommit = true

        connection.createStatement().use { statement ->
            statement.execute("DROP TABLE IF EXISTS lobby CASCADE")
            statement.execute("DROP TABLE IF EXISTS flyway_schema_history CASCADE")
        }
    }

    /** The table as it stands on a database created before TOURNAMENT existed. */
    private fun createLegacyTable() {
        connection.createStatement().use { statement ->
            statement.execute(
                """
                CREATE TABLE lobby (
                    id   varchar(32) PRIMARY KEY,
                    type varchar(255) NOT NULL,
                    CONSTRAINT lobby_type_check CHECK (type IN ('PUBLIC', 'CHALLENGE'))
                )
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
                .baselineVersion("64")
                .target("66")
                .load()

        flyway.baseline()
        flyway.migrate()
    }

    private fun insert(type: String): Result<Unit> =
        runCatching {
            connection.prepareStatement("INSERT INTO lobby (id, type) VALUES (?, ?)").use { statement ->
                statement.setString(1, "l-$type")
                statement.setString(2, type)
                statement.executeUpdate()
            }
        }

    @Test
    fun `before it runs, an arena pairing cannot be opened at all`() {
        createLegacyTable()

        assertThat(insert("TOURNAMENT").isFailure).isTrue()
    }

    @Test
    fun `it admits every current game type`() {
        createLegacyTable()

        migrate()

        for (type in listOf("PUBLIC", "CHALLENGE", "TOURNAMENT")) {
            assertThat(insert(type).isSuccess).describedAs("insert of type %s", type).isTrue()
        }
    }

    @Test
    fun `it still rejects a type that is not in the enum`() {
        createLegacyTable()

        migrate()

        assertThat(insert("LADDER").isFailure).isTrue()
    }

    @Test
    fun `a missing table is skipped rather than failing the migration`() {
        migrate()

        assertThat(
            connection.createStatement().use { statement ->
                statement.executeQuery("SELECT to_regclass('public.lobby') IS NULL").use { rows ->
                    rows.next()
                    rows.getBoolean(1)
                }
            },
        ).isTrue()
    }

    companion object {
        private val postgres =
            PostgreSQLContainer("postgres:18-alpine")
                .withDatabaseName("lobbymigration")
                .withUsername("postgres")
                .withPassword("postgres")
                .apply { start() }
    }
}
