package com.playchess2earn.chess.migration

import db.migration.V56__Collusion_indexes
import org.assertj.core.api.Assertions.assertThat
import org.flywaydb.core.Flyway
import org.flywaydb.core.api.migration.Context
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.testcontainers.containers.PostgreSQLContainer
import java.sql.Connection
import java.sql.DriverManager

/**
 * The collusion index migration, run against a real Postgres.
 *
 * It is a Java migration rather than a .sql file for one reason — `CREATE INDEX
 * CONCURRENTLY` cannot run inside a transaction — and that reason is invisible
 * to every other kind of test. A `.sql` script would have been executed by
 * Flyway inside a transaction and failed with *"CREATE INDEX CONCURRENTLY
 * cannot run inside a transaction block"*, which nothing but a real connection
 * to a real Postgres will tell us.
 *
 * Its own container rather than [com.playchess2earn.chess.PostgresRepositoryTest]:
 * that harness deliberately runs with Flyway off and lets Hibernate build the
 * schema, so it can say nothing about a migration. This one owns its database
 * outright, because the migration issues DDL that must not run inside anybody
 * else's transaction.
 */
class CollusionIndexMigrationTest {
    private lateinit var connection: Connection

    @BeforeEach
    fun setUp() {
        connection = DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password)
        connection.autoCommit = true

        connection.createStatement().use { statement ->
            statement.execute("DROP TABLE IF EXISTS lobby, game_rounds, auth_sessions CASCADE")
        }
    }

    /**
     * Flyway hands the migration a [Context]; only the connection is used.
     *
     * The outer receiver is spelled out deliberately: Kotlin exposes the Java
     * getter `getConnection()` as a synthetic `connection` property, so a bare
     * `connection` here would resolve to *this object's own* getter and recurse
     * until the stack ran out.
     */
    private fun run() {
        val outer = connection

        V56__Collusion_indexes().migrate(
            object : Context {
                override fun getConfiguration(): org.flywaydb.core.api.configuration.Configuration? = null

                override fun getConnection(): Connection = outer
            },
        )
    }

    private fun indexes(table: String): List<String> =
        connection
            .prepareStatement("SELECT indexname FROM pg_indexes WHERE tablename = ?")
            .use { statement ->
                statement.setString(1, table)
                statement.executeQuery().use { rows ->
                    generateSequence { if (rows.next()) rows.getString(1) else null }.toList()
                }
            }

    private fun isValid(name: String): Boolean =
        connection
            .prepareStatement(
                "SELECT i.indisvalid FROM pg_index i JOIN pg_class c ON c.oid = i.indexrelid WHERE c.relname = ?",
            ).use { statement ->
                statement.setString(1, name)
                statement.executeQuery().use { rows -> rows.next() && rows.getBoolean(1) }
            }

    private fun createLobby() {
        connection.createStatement().use { statement ->
            statement.execute(
                """
                CREATE TABLE lobby (
                    id              varchar(32) PRIMARY KEY,
                    white_player_id bigint,
                    black_player_id bigint,
                    creator_id      bigint,
                    bet             numeric(19, 4) NOT NULL DEFAULT 0,
                    created_at      timestamptz
                )
                """.trimIndent(),
            )
        }
    }

    @Test
    fun `it builds its indexes concurrently, which a transaction would have refused`() {
        // THE test. Wrap this statement in a transaction and Postgres answers
        // "CREATE INDEX CONCURRENTLY cannot run inside a transaction block" —
        // which is what the .sql version of this migration would have done, and
        // what nothing short of a real connection can demonstrate.
        createLobby()

        run()

        assertThat(indexes("lobby"))
            .contains(
                "idx_lobby_white_player",
                "idx_lobby_black_player",
                "idx_lobby_creator",
                "idx_lobby_pair_staked",
            )

        assertThat(isValid("idx_lobby_pair_staked")).isTrue()
    }

    @Test
    fun `a transaction is exactly what it refuses to run in`() {
        // Pins the reason `canExecuteInTransaction` is overridden. If somebody
        // ever converts this back to a .sql file, this is the failure they get.
        createLobby()

        connection.autoCommit = false

        val error = runCatching { run() }.exceptionOrNull()

        assertThat(error).isNotNull()
        assertThat(error!!.message).contains("CONCURRENTLY")

        connection.rollback()
        connection.autoCommit = true
    }

    @Test
    fun `it declares that it cannot run in a transaction`() {
        assertThat(V56__Collusion_indexes().canExecuteInTransaction()).isFalse()
    }

    @Test
    fun `Flyway finds it at the same location as the SQL migrations`() {
        // The quiet failure mode this guards against: a Java migration is
        // discovered by scanning the *package* that the configured location maps
        // to, so `classpath:db/migration` finds `db.migration.V56__…` only
        // because the class sits in that package rather than under
        // com.playchess2earn.chess like everything else in this codebase. Move
        // it somewhere tidier and Flyway silently stops applying it — no error,
        // just a version that never runs and indexes that never appear.
        val flyway =
            Flyway
                .configure()
                .dataSource(postgres.jdbcUrl, postgres.username, postgres.password)
                .locations("classpath:db/migration")
                .baselineOnMigrate(true)
                .load()

        val resolved = flyway.info().all().singleOrNull { it.version?.version == "56" }

        assertThat(resolved).isNotNull
        assertThat(resolved!!.description).isEqualTo("Collusion indexes")

        // JDBC, not SQL — the whole point. A .sql file would run in a
        // transaction and CONCURRENTLY would be rejected.
        assertThat(resolved.type.name()).isEqualTo("JDBC")
    }

    @Test
    fun `a missing table is skipped rather than failing the migration`() {
        // On a fresh database Flyway runs before Hibernate creates anything, so
        // every table here can legitimately be absent. Failing would block the
        // whole startup.
        run()

        assertThat(indexes("lobby")).isEmpty()
    }

    @Test
    fun `running it twice changes nothing`() {
        createLobby()

        run()

        val first = indexes("lobby").sorted()

        run()

        assertThat(indexes("lobby").sorted()).isEqualTo(first)
    }

    @Test
    fun `an index left invalid by a failed build is rebuilt rather than kept`() {
        // A concurrent build that dies partway leaves the index behind with
        // indisvalid = false. Postgres will not use it and IF NOT EXISTS will not
        // replace it, so without the drop this would be a permanently dead index
        // that nothing ever notices.
        createLobby()
        run()

        connection.createStatement().use { statement ->
            statement.execute(
                """
                UPDATE pg_index SET indisvalid = false
                WHERE indexrelid = 'idx_lobby_white_player'::regclass
                """.trimIndent(),
            )
        }

        assertThat(isValid("idx_lobby_white_player")).isFalse()

        run()

        assertThat(isValid("idx_lobby_white_player")).isTrue()
    }

    companion object {
        private val postgres =
            PostgreSQLContainer("postgres:18-alpine")
                .withDatabaseName("migration")
                .withUsername("postgres")
                .withPassword("postgres")
                .apply { start() }

        @JvmStatic
        @AfterAll
        fun tearDown() {
            // The container is left to Testcontainers' reaper, like the shared one.
        }
    }
}
