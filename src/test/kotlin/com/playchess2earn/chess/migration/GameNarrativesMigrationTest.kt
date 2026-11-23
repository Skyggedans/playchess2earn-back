package com.playchess2earn.chess.migration

import org.assertj.core.api.Assertions.assertThat
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.testcontainers.containers.PostgreSQLContainer
import java.sql.Connection
import java.sql.DriverManager

/**
 * V160, run against a real Postgres (EG-803).
 *
 * The recap moves from one `narrative_text` per round in `game_analyses` to a
 * row per (game, round, language) in `game_narratives`. The recaps already
 * written move over under the site language their tag belongs to; one in a
 * language the site is not offered in, or with no language at all, stays
 * behind to be written again, and the old columns keep their data.
 */
class GameNarrativesMigrationTest {
    private lateinit var connection: Connection

    @BeforeEach
    fun setUp() {
        connection = DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password)
        connection.autoCommit = true

        connection.createStatement().use { statement ->
            statement.execute("DROP TABLE IF EXISTS game_narratives CASCADE")
            statement.execute("DROP TABLE IF EXISTS game_analyses CASCADE")
            statement.execute("DROP TABLE IF EXISTS flyway_schema_history CASCADE")
        }
    }

    /** The table as V7, V10 and V130 left it, with one row per recap below. */
    private fun createLegacyTable() {
        connection.createStatement().use { statement ->
            statement.execute(
                """
                CREATE TABLE game_analyses (
                    game_id        varchar(255) NOT NULL,
                    round_number   integer      NOT NULL,
                    status         varchar(32)  NOT NULL,
                    narrative_text text,
                    narrative_lang varchar(8),
                    PRIMARY KEY (game_id, round_number)
                )
                """.trimIndent(),
            )
            statement.execute(
                """
                INSERT INTO game_analyses (game_id, round_number, status, narrative_text, narrative_lang) VALUES
                    ('en', 1, 'READY', 'A sharp game.', 'en'),
                    ('ru', 2, 'READY', 'Острая партия.', 'ru'),
                    ('br', 1, 'READY', 'Uma partida afiada.', 'pt-BR'),
                    ('cn', 1, 'READY', '一盘激烈的棋。', 'zh_CN'),
                    ('it', 1, 'READY', 'Una partita tagliente.', 'it'),
                    ('nolang', 1, 'READY', 'Told once.', NULL),
                    ('blank', 1, 'READY', '  ', 'en'),
                    ('none', 1, 'READY', NULL, NULL)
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
                .baselineVersion("159")
                .target("160")
                .load()

        flyway.baseline()
        flyway.migrate()
    }

    private fun recaps(): Set<List<Any?>> =
        connection.createStatement().use { statement ->
            statement
                .executeQuery("SELECT game_id, round_number, lang, status, recap_text, claim_token FROM game_narratives")
                .use { rows ->
                    buildSet {
                        while (rows.next()) {
                            add((1..6).map { rows.getObject(it) })
                        }
                    }
                }
        }

    @Test
    fun `every recap written in a site language moves over as READY under that language`() {
        createLegacyTable()

        migrate()

        assertThat(recaps()).containsExactlyInAnyOrder(
            listOf("en", 1, "en", "READY", "A sharp game.", null),
            listOf("ru", 2, "ru", "READY", "Острая партия.", null),
            listOf("br", 1, "pt", "READY", "Uma partida afiada.", null),
            listOf("cn", 1, "zh", "READY", "一盘激烈的棋。", null),
        )
    }

    @Test
    fun `the old columns keep what they held`() {
        createLegacyTable()

        migrate()

        val kept =
            connection.createStatement().use { statement ->
                statement.executeQuery("SELECT count(*) FROM game_analyses WHERE narrative_text IS NOT NULL").use {
                    it.next()
                    it.getInt(1)
                }
            }

        assertThat(kept).isEqualTo(7)
    }

    @Test
    fun `a recap in one language holds no other, and only the two statuses are taken`() {
        createLegacyTable()

        migrate()

        fun insert(
            lang: String,
            status: String,
        ): Result<Unit> =
            runCatching {
                connection.createStatement().use {
                    it.execute("INSERT INTO game_narratives (game_id, round_number, lang, status) VALUES ('en', 1, '$lang', '$status')")
                }
            }

        assertThat(insert("en", "GENERATING").isFailure).isTrue()
        assertThat(insert("ru", "GENERATING").isSuccess).isTrue()
        assertThat(insert("fr", "BOGUS").isFailure).isTrue()
    }

    @Test
    fun `a database with no analyses yet gets the table and nothing else`() {
        migrate()

        assertThat(recaps()).isEmpty()
    }

    companion object {
        private val postgres =
            PostgreSQLContainer("postgres:18-alpine")
                .withDatabaseName("gamenarrativesmigration")
                .withUsername("postgres")
                .withPassword("postgres")
                .apply { start() }
    }
}
