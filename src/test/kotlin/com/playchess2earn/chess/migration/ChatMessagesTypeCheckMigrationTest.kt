package com.playchess2earn.chess.migration

import org.assertj.core.api.Assertions.assertThat
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.testcontainers.containers.PostgreSQLContainer
import java.sql.Connection
import java.sql.DriverManager

/**
 * V62, run against a real Postgres.
 *
 * The bug it fixes is one that only an existing database has: `chat_messages`
 * is created by `ddl-auto`, Hibernate emits a `CHECK` for the `@Enumerated`
 * type column, and `update` never widens it when the enum gains a value. Both
 * `SPECTATOR` and `TOURNAMENT` shipped without a migration, so on a database
 * created before them every spectator and every arena message dies on insert —
 * while a freshly built test schema, which is what every other test runs on,
 * has the constraint Hibernate generated *today* and is perfectly green.
 *
 * Its own container rather than [com.playchess2earn.chess.PostgresRepositoryTest]:
 * that harness runs with `flyway.enabled: false` and lets Hibernate build the
 * schema, so by construction it can say nothing about a migration.
 */
class ChatMessagesTypeCheckMigrationTest {
    private lateinit var connection: Connection

    @BeforeEach
    fun setUp() {
        connection = DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password)
        connection.autoCommit = true

        connection.createStatement().use { statement ->
            statement.execute("DROP TABLE IF EXISTS chat_messages CASCADE")
            statement.execute("DROP TABLE IF EXISTS flyway_schema_history CASCADE")
        }
    }

    /** The table as it stands on a database created before SPECTATOR existed. */
    private fun createLegacyTable() {
        connection.createStatement().use { statement ->
            statement.execute(
                """
                CREATE TABLE chat_messages (
                    id            uuid PRIMARY KEY,
                    type          varchar(255) NOT NULL,
                    content       varchar(255),
                    lobby_game_id varchar(255) NOT NULL,
                    CONSTRAINT chat_messages_type_check
                        CHECK (type IN ('PRIVATE', 'IN_GAME', 'SYSTEM'))
                )
                """.trimIndent(),
            )
        }
    }

    /**
     * Baseline at 61 and apply only V62.
     *
     * Baselined explicitly rather than via `baselineOnMigrate`, which only
     * triggers on a non-empty schema: the missing-table test starts empty, and
     * without this Flyway would try to run V1..V62 — which this migration set
     * cannot do from nothing (see the comment in `src/test/resources/application.yml`).
     */
    private fun migrate() {
        val flyway =
            Flyway
                .configure()
                .dataSource(postgres.jdbcUrl, postgres.username, postgres.password)
                .locations("classpath:db/migration")
                .baselineVersion("61")
                .target("62")
                .load()

        flyway.baseline()
        flyway.migrate()
    }

    private fun insert(
        type: String,
        content: String = "hi",
    ): Result<Unit> =
        runCatching {
            connection
                .prepareStatement(
                    "INSERT INTO chat_messages (id, type, content, lobby_game_id) VALUES (gen_random_uuid(), ?, ?, 'room-1')",
                ).use { statement ->
                    statement.setString(1, type)
                    statement.setString(2, content)
                    statement.executeUpdate()
                }
        }

    private fun contentType(): String =
        connection
            .prepareStatement(
                "SELECT data_type FROM information_schema.columns WHERE table_name = 'chat_messages' AND column_name = 'content'",
            ).use { statement ->
                statement.executeQuery().use { rows ->
                    rows.next()
                    rows.getString(1)
                }
            }

    @Test
    fun `before it runs, a spectator and an arena message are both rejected`() {
        // The state of every database created before those enum values shipped —
        // and the reason this migration exists at all.
        createLegacyTable()

        assertThat(insert("SPECTATOR").isFailure).isTrue()
        assertThat(insert("TOURNAMENT").isFailure).isTrue()
    }

    @Test
    fun `it admits every current message type`() {
        createLegacyTable()

        migrate()

        for (type in listOf("PRIVATE", "IN_GAME", "SPECTATOR", "SYSTEM", "TOURNAMENT")) {
            assertThat(insert(type).isSuccess)
                .describedAs("insert of type %s", type)
                .isTrue()
        }
    }

    @Test
    fun `it still rejects a type that is not in the enum`() {
        // The constraint is widened, not dropped — a typo in a new enum value
        // must still fail loudly rather than land as data.
        createLegacyTable()

        migrate()

        assertThat(insert("SHOUTING").isFailure).isTrue()
    }

    @Test
    fun `it widens content past the 255 characters ddl-auto gave it`() {
        // Without this a long message dies at saveAndFlush with a
        // DataIntegrityViolationException, which is not a StompException, so
        // ControllerAdvice never routes it and the sender is told nothing.
        createLegacyTable()

        assertThat(insert("IN_GAME", "x".repeat(300)).isFailure).isTrue()

        migrate()

        assertThat(contentType()).isEqualTo("text")
        assertThat(insert("IN_GAME", "x".repeat(300)).isSuccess).isTrue()
    }

    @Test
    fun `a missing table is skipped rather than failing the migration`() {
        // On a fresh database Flyway runs before Hibernate creates anything, so
        // chat_messages can legitimately be absent. Failing would block startup.
        migrate()

        assertThat(
            connection.createStatement().use { statement ->
                statement.executeQuery("SELECT to_regclass('public.chat_messages') IS NULL").use { rows ->
                    rows.next()
                    rows.getBoolean(1)
                }
            },
        ).isTrue()
    }

    companion object {
        private val postgres =
            PostgreSQLContainer("postgres:18-alpine")
                .withDatabaseName("chatmigration")
                .withUsername("postgres")
                .withPassword("postgres")
                .apply { start() }
    }
}
