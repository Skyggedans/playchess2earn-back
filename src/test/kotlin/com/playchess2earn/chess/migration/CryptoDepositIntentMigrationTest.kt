package com.playchess2earn.chess.migration

import org.assertj.core.api.Assertions.assertThat
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.testcontainers.containers.PostgreSQLContainer
import java.sql.Connection
import java.sql.DriverManager

/**
 * V70, run against a real Postgres.
 *
 * The partial unique index is the reason this exists. It is what makes "attach
 * this transfer to the open request" have exactly one answer, and Hibernate
 * cannot express it — so `ddl-auto` builds the table without it and no
 * `@DataJpaTest` can prove it, because that slice runs with Flyway off. Left
 * unproved, two racing requests would both stay open and a deposit would attach
 * to whichever the query happened to return first.
 */
class CryptoDepositIntentMigrationTest {
    private lateinit var connection: Connection

    @BeforeEach
    fun setUp() {
        connection = DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password)
        connection.autoCommit = true

        connection.createStatement().use { statement ->
            statement.execute("DROP TABLE IF EXISTS crypto_deposits CASCADE")
            statement.execute("DROP TABLE IF EXISTS crypto_deposit_intents CASCADE")
            statement.execute("DROP TABLE IF EXISTS crypto_addresses CASCADE")
            statement.execute("DROP TABLE IF EXISTS users CASCADE")
            statement.execute("DROP TABLE IF EXISTS flyway_schema_history CASCADE")
        }
    }

    /** Only what the new table's foreign keys point at. */
    private fun createReferencedTables() {
        connection.createStatement().use { statement ->
            statement.execute("CREATE TABLE users (id bigint PRIMARY KEY)")
            statement.execute("CREATE TABLE crypto_addresses (id bigint PRIMARY KEY)")
            statement.execute("INSERT INTO users (id) VALUES (1), (2)")
            statement.execute("INSERT INTO crypto_addresses (id) VALUES (1)")
        }
    }

    private fun createDepositsTable() {
        connection.createStatement().use { statement ->
            statement.execute(
                """
                CREATE TABLE crypto_deposits (
                    id      bigserial PRIMARY KEY,
                    user_id bigint NOT NULL,
                    tx_hash varchar(255) NOT NULL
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
                .baselineVersion("69")
                .target("70")
                .load()

        flyway.baseline()
        flyway.migrate()
    }

    private fun insertIntent(
        userId: Long = 1,
        token: String = "USDT",
        status: String = "OPEN",
        expected: String = "25.00",
    ): Result<Unit> =
        runCatching {
            connection
                .createStatement()
                .use { statement ->
                    statement.executeUpdate(
                        """
                        INSERT INTO crypto_deposit_intents
                            (user_id, address_id, network, token, expected_amount_usd, status, expires_at)
                        VALUES ($userId, 1, 'ETH', '$token', $expected, '$status', now() + interval '30 minutes')
                        """.trimIndent(),
                    )
                }.let { }
        }

    @Test
    fun `only one request can be open for a user, network and token at a time`() {
        createReferencedTables()
        migrate()

        assertThat(insertIntent().isSuccess).isTrue()
        assertThat(insertIntent().isFailure).isTrue()
    }

    @Test
    fun `a different token, network-side, is a separate slot`() {
        createReferencedTables()
        migrate()

        assertThat(insertIntent(token = "USDT").isSuccess).isTrue()
        assertThat(insertIntent(token = "USDC").isSuccess).isTrue()
    }

    @Test
    fun `another user's open request does not collide`() {
        createReferencedTables()
        migrate()

        assertThat(insertIntent(userId = 1).isSuccess).isTrue()
        assertThat(insertIntent(userId = 2).isSuccess).isTrue()
    }

    @Test
    fun `closed requests pile up without ever colliding`() {
        // The index has to be partial: these accumulate forever.
        createReferencedTables()
        migrate()

        repeat(3) { assertThat(insertIntent(status = "CANCELLED").isSuccess).isTrue() }
        repeat(3) { assertThat(insertIntent(status = "SUPERSEDED").isSuccess).isTrue() }
        assertThat(insertIntent(status = "OPEN").isSuccess).isTrue()
    }

    @Test
    fun `a status that is not in the enum is refused`() {
        createReferencedTables()
        migrate()

        assertThat(insertIntent(status = "EXPIRED").isFailure).isTrue()
    }

    @Test
    fun `a request to send nothing is refused`() {
        createReferencedTables()
        migrate()

        assertThat(insertIntent(expected = "0").isFailure).isTrue()
    }

    @Test
    fun `a transfer may carry no request at all`() {
        // The ordinary case: crediting never depends on one existing.
        createReferencedTables()
        createDepositsTable()
        migrate()

        val inserted =
            runCatching {
                connection.createStatement().use { statement ->
                    statement.executeUpdate("INSERT INTO crypto_deposits (user_id, tx_hash) VALUES (1, '0xtx')")
                }
            }

        assertThat(inserted.isSuccess).isTrue()
    }

    @Test
    fun `a missing deposits table is skipped rather than failing the migration`() {
        createReferencedTables()

        migrate()

        assertThat(
            connection.createStatement().use { statement ->
                statement.executeQuery("SELECT to_regclass('public.crypto_deposits') IS NULL").use { rows ->
                    rows.next()
                    rows.getBoolean(1)
                }
            },
        ).isTrue()
    }

    companion object {
        private val postgres =
            PostgreSQLContainer("postgres:18-alpine")
                .withDatabaseName("depositintentmigration")
                .withUsername("postgres")
                .withPassword("postgres")
                .apply { start() }
    }
}
