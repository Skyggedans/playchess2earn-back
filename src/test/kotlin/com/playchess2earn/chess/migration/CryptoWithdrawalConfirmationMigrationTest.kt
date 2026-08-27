package com.playchess2earn.chess.migration

import org.assertj.core.api.Assertions.assertThat
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.testcontainers.containers.PostgreSQLContainer
import java.sql.Connection
import java.sql.DriverManager

/**
 * V106, run against a real Postgres.
 *
 * The partial unique index is the reason this exists. "One live challenge per
 * account" is what makes asking for a second code supersede the first rather
 * than leave two usable, and Hibernate cannot express it — so ddl-auto builds
 * the table without it and no @DataJpaTest can prove any of this.
 */
class CryptoWithdrawalConfirmationMigrationTest {
    private lateinit var connection: Connection

    @BeforeEach
    fun setUp() {
        connection = DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password)
        connection.autoCommit = true

        connection.createStatement().use { statement ->
            statement.execute("DROP TABLE IF EXISTS crypto_withdrawal_confirmations CASCADE")
            statement.execute("DROP TABLE IF EXISTS kyc_documents CASCADE")
            statement.execute("DROP TABLE IF EXISTS kyc_verifications CASCADE")
            statement.execute("DROP TABLE IF EXISTS users CASCADE")
            statement.execute("DROP TABLE IF EXISTS flyway_schema_history CASCADE")
        }

        migrate()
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
                .baselineVersion("104")
                .target("106")
                .load()

        flyway.baseline()
        flyway.migrate()
    }

    private fun insert(userId: Long, isConsumed: Boolean) = runCatching {
        connection.createStatement().use { statement ->
            statement.execute(
                """
                INSERT INTO crypto_withdrawal_confirmations
                    (user_id, code_hash, request_hash, amount_usd, expires_at, consumed_at)
                VALUES ($userId, 'hash', 'reqhash', 50.0000, now() + interval '10 minutes',
                        ${if (isConsumed) "now()" else "NULL"})
                """.trimIndent(),
            )
        }
    }

    @Test
    fun `an account may have only one live challenge`() {
        assertThat(insert(1, isConsumed = false).isSuccess).isTrue()
        assertThat(insert(1, isConsumed = false).isFailure).isTrue()
    }

    @Test
    fun `spending a challenge frees the slot`() {
        assertThat(insert(1, isConsumed = true).isSuccess).isTrue()
        assertThat(insert(1, isConsumed = false).isSuccess).isTrue()
    }

    @Test
    fun `spent challenges pile up without ever colliding`() {
        // The index has to be partial, or a second withdrawal would be
        // impossible for the rest of the account's life.
        assertThat(insert(1, isConsumed = true).isSuccess).isTrue()
        assertThat(insert(1, isConsumed = true).isSuccess).isTrue()
        assertThat(insert(1, isConsumed = true).isSuccess).isTrue()
    }

    @Test
    fun `another account's live challenge does not collide`() {
        assertThat(insert(1, isConsumed = false).isSuccess).isTrue()
        assertThat(insert(2, isConsumed = false).isSuccess).isTrue()
    }

    companion object {
        private val postgres =
            PostgreSQLContainer("postgres:18-alpine")
                .withDatabaseName("withdrawalconfirmationmigration")
                .withUsername("postgres")
                .withPassword("postgres")
                .apply { start() }
    }
}
