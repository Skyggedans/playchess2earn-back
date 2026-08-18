package com.playchess2earn.chess.migration

import org.assertj.core.api.Assertions.assertThat
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.testcontainers.containers.PostgreSQLContainer
import java.sql.Connection
import java.sql.DriverManager

/**
 * V71, run against a real Postgres.
 *
 * The unique constraint on user_id is the reason this exists: it is what makes
 * "this user's standing instruction" have exactly one answer. Two rows for one
 * user would file two withdrawals per tick, and Hibernate's ddl-auto builds the
 * table without the constraint, so no @DataJpaTest can prove it.
 */
class CryptoAutoWithdrawalMigrationTest {
    private lateinit var connection: Connection

    @BeforeEach
    fun setUp() {
        connection = DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password)
        connection.autoCommit = true

        connection.createStatement().use { statement ->
            statement.execute("DROP TABLE IF EXISTS crypto_auto_withdrawals CASCADE")
            statement.execute("DROP TABLE IF EXISTS users CASCADE")
            statement.execute("DROP TABLE IF EXISTS flyway_schema_history CASCADE")
        }
    }

    private fun migrate() {
        connection.createStatement().use { statement ->
            statement.execute("CREATE TABLE users (id bigint PRIMARY KEY)")
            statement.execute("INSERT INTO users (id) VALUES (1), (2)")
        }

        val flyway =
            Flyway
                .configure()
                .dataSource(postgres.jdbcUrl, postgres.username, postgres.password)
                .locations("classpath:db/migration")
                .baselineVersion("70")
                .target("71")
                .load()

        flyway.baseline()
        flyway.migrate()
    }

    private fun insert(userId: Long) {
        connection.createStatement().use { statement ->
            statement.execute(
                """
                INSERT INTO crypto_auto_withdrawals
                    (user_id, enabled, threshold_usd, network, token, to_address)
                VALUES ($userId, true, 50.0000, 'ETH', 'USDT', '0xdest')
                """.trimIndent(),
            )
        }
    }

    @Test
    fun `one standing instruction per user`() {
        migrate()
        insert(1L)

        assertThat(runCatching { insert(1L) }.isFailure).isTrue()
        assertThat(runCatching { insert(2L) }.isSuccess).isTrue()
    }

    @Test
    fun `the network column refuses a chain we do not run`() {
        migrate()

        val failure =
            runCatching {
                connection.createStatement().use { statement ->
                    statement.execute(
                        """
                        INSERT INTO crypto_auto_withdrawals
                            (user_id, enabled, threshold_usd, network, token, to_address)
                        VALUES (1, true, 50.0000, 'SOL', 'USDT', 'dest')
                        """.trimIndent(),
                    )
                }
            }

        assertThat(failure.isFailure).isTrue()
    }

    companion object {
        private val postgres =
            PostgreSQLContainer("postgres:18-alpine")
                .withDatabaseName("autowithdrawalmigration")
                .withUsername("postgres")
                .withPassword("postgres")
                .apply { start() }
    }
}
