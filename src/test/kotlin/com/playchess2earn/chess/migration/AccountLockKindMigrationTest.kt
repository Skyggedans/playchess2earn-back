package com.playchess2earn.chess.migration

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.testcontainers.containers.PostgreSQLContainer
import java.sql.Connection
import java.sql.DriverManager
import java.sql.ResultSet
import java.sql.SQLException

/**
 * V156, run against a real Postgres: an account lock gets a kind, and every
 * lock that stood before it is a FREEZE (EG-782) — before the kind existed a
 * locked player kept their wallet, so that is what those locks keep.
 *
 * Its own container rather than `PostgresRepositoryTest`, for the reason
 * `AuthHygieneMigrationTest` gives.
 */
class AccountLockKindMigrationTest {
    private lateinit var connection: Connection

    @BeforeEach
    fun setUp() {
        connection = DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password)
        connection.autoCommit = true

        connection.createStatement().use { statement ->
            statement.execute("DROP TABLE IF EXISTS account_locks CASCADE")
            statement.execute("DROP TABLE IF EXISTS flyway_schema_history CASCADE")
        }
    }

    /** The table as V32 left it, with one lock already standing. Only the columns the inserts touch. */
    private fun createTable() {
        connection.createStatement().use { statement ->
            statement.execute(
                """
                CREATE TABLE account_locks (
                    id        bigint PRIMARY KEY,
                    user_id   bigint NOT NULL,
                    reason    varchar(255) NOT NULL,
                    locked_at timestamp NOT NULL
                )
                """.trimIndent(),
            )
            statement.execute("INSERT INTO account_locks (id, user_id, reason, locked_at) VALUES (1, 11, 'Old lock', now())")
        }
    }

    private fun migrate() {
        val flyway =
            Flyway
                .configure()
                .dataSource(postgres.jdbcUrl, postgres.username, postgres.password)
                .locations("classpath:db/migration")
                .baselineVersion("155")
                .target("156")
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
                assertThat(rows.next()).`as`("a row for: %s", sql).isTrue()
                read(rows)
            }
        }

    private fun kindOf(id: Long): String = query("SELECT kind FROM account_locks WHERE id = $id") { it.getString(1) }

    @Test
    fun `every lock that stood before the kind existed is a freeze`() {
        createTable()

        migrate()

        assertThat(kindOf(1)).isEqualTo("FREEZE")

        val nullable =
            query(
                """
                SELECT is_nullable FROM information_schema.columns
                WHERE table_name = 'account_locks' AND column_name = 'kind'
                """.trimIndent(),
            ) { it.getString(1) }
        assertThat(nullable).isEqualTo("NO")
    }

    @Test
    fun `a new lock may be a ban, defaults to a freeze, and may be nothing else`() {
        createTable()

        migrate()

        connection.createStatement().use {
            it.execute("INSERT INTO account_locks (id, user_id, reason, locked_at, kind) VALUES (2, 22, 'Fraud', now(), 'BAN')")
            it.execute("INSERT INTO account_locks (id, user_id, reason, locked_at) VALUES (4, 44, 'Review', now())")
        }
        assertThat(kindOf(2)).isEqualTo("BAN")
        assertThat(kindOf(4)).isEqualTo("FREEZE")

        assertThatThrownBy {
            connection.createStatement().use {
                it.execute("INSERT INTO account_locks (id, user_id, reason, locked_at, kind) VALUES (3, 33, 'x', now(), 'MUTE')")
            }
        }.isInstanceOf(SQLException::class.java)
            .hasMessageContaining("account_locks_kind_check")
    }

    @Test
    fun `a database with no lock table is left alone`() {
        migrate()

        assertThat(query("SELECT to_regclass('public.account_locks') IS NULL") { it.getBoolean(1) }).isTrue()
    }

    companion object {
        private val postgres =
            PostgreSQLContainer("postgres:18-alpine")
                .withDatabaseName("accountlockkind")
                .withUsername("postgres")
                .withPassword("postgres")
                .apply { start() }
    }
}
