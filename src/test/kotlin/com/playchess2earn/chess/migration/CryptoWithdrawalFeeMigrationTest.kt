package com.playchess2earn.chess.migration

import org.assertj.core.api.Assertions.assertThat
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.testcontainers.containers.PostgreSQLContainer
import java.sql.Connection
import java.sql.DriverManager

/**
 * V69, run against a real Postgres.
 *
 * The withdrawal fee changes sides here, and the danger is entirely in the rows
 * that already exist. They were written when the fee sat on top: their `amount`
 * was broadcast in full. If the backfill were wrong — or absent — a request
 * filed before the deploy and broadcast after it would go out a fee short, and
 * every completed payout in the history would be re-read under rules that did
 * not exist when it was made.
 */
class CryptoWithdrawalFeeMigrationTest {
    private lateinit var connection: Connection

    @BeforeEach
    fun setUp() {
        connection = DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password)
        connection.autoCommit = true

        connection.createStatement().use { statement ->
            statement.execute("DROP TABLE IF EXISTS crypto_withdrawals CASCADE")
            statement.execute("DROP TABLE IF EXISTS flyway_schema_history CASCADE")
        }
    }

    /** The table as it stands on a database where the fee was charged on top. */
    private fun createLegacyTable() {
        connection.createStatement().use { statement ->
            statement.execute(
                """
                CREATE TABLE crypto_withdrawals (
                    id               bigserial PRIMARY KEY,
                    user_id          bigint NOT NULL,
                    network          varchar(255) NOT NULL,
                    token            varchar(255) NOT NULL,
                    to_address       varchar(255) NOT NULL,
                    amount           numeric(36, 18) NOT NULL,
                    amount_usd       numeric(18, 4) NOT NULL,
                    fee_usd          numeric(18, 4) NOT NULL,
                    total_charge_usd numeric(18, 4) NOT NULL,
                    status           varchar(255) NOT NULL
                )
                """.trimIndent(),
            )
        }
    }

    /** One in-flight payout and one already paid, both under the old meaning. */
    private fun seedLegacyRows() {
        connection.createStatement().use { statement ->
            statement.execute(
                """
                INSERT INTO crypto_withdrawals
                    (user_id, network, token, to_address, amount, amount_usd, fee_usd, total_charge_usd, status)
                VALUES
                    (1, 'ETH', 'USDT', '0xdest', 100, 100, 1, 101, 'REQUESTED'),
                    (2, 'TRX', 'USDC', 'Tdest',   50,  50, 1,  51, 'COMPLETED')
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
                .baselineVersion("68")
                .target("69")
                .load()

        flyway.baseline()
        flyway.migrate()
    }

    private fun column(
        name: String,
        status: String,
    ): String? =
        connection.createStatement().use { statement ->
            statement.executeQuery("SELECT $name FROM crypto_withdrawals WHERE status = '$status'").use { rows ->
                rows.next()
                rows.getString(1)
            }
        }

    private fun insert(
        netAmount: String,
        feeMode: String,
    ): Result<Unit> =
        runCatching {
            connection
                .createStatement()
                .use { statement ->
                    statement.executeUpdate(
                        """
                        INSERT INTO crypto_withdrawals
                            (user_id, network, token, to_address, amount, amount_usd, fee_usd,
                             total_charge_usd, status, net_amount, fee_mode)
                        VALUES (3, 'ETH', 'USDT', '0xdest', 100, 100, 1, 100, 'REQUESTED', $netAmount, '$feeMode')
                        """.trimIndent(),
                    )
                }.let { }
        }

    @Test
    fun `before it runs, an in-flight payout has no net amount at all`() {
        createLegacyTable()
        seedLegacyRows()

        val hasColumn =
            connection.createStatement().use { statement ->
                statement
                    .executeQuery(
                        "SELECT count(*) FROM information_schema.columns " +
                            "WHERE table_name = 'crypto_withdrawals' AND column_name = 'net_amount'",
                    ).use { rows ->
                        rows.next()
                        rows.getInt(1)
                    }
            }

        assertThat(hasColumn).isZero()
    }

    @Test
    fun `every existing row keeps the fee-on-top meaning it was written under`() {
        createLegacyTable()
        seedLegacyRows()

        migrate()

        // The chain carried the full amount back then, so that is the net.
        assertThat(column("net_amount", "REQUESTED")).isEqualTo("100.000000000000000000")
        assertThat(column("net_amount", "COMPLETED")).isEqualTo("50.000000000000000000")
        assertThat(column("fee_mode", "REQUESTED")).isEqualTo("ADDED")
        assertThat(column("fee_mode", "COMPLETED")).isEqualTo("ADDED")
    }

    @Test
    fun `a net above the gross is refused`() {
        createLegacyTable()
        migrate()

        assertThat(insert(netAmount = "101", feeMode = "DEDUCTED").isFailure).isTrue()
    }

    @Test
    fun `a negative net is refused`() {
        createLegacyTable()
        migrate()

        assertThat(insert(netAmount = "-1", feeMode = "DEDUCTED").isFailure).isTrue()
    }

    @Test
    fun `it admits both meanings and nothing else`() {
        createLegacyTable()
        migrate()

        assertThat(insert(netAmount = "99", feeMode = "DEDUCTED").isSuccess).isTrue()
        assertThat(insert(netAmount = "100", feeMode = "ADDED").isSuccess).isTrue()
        assertThat(insert(netAmount = "99", feeMode = "SUBTRACTED").isFailure).isTrue()
    }

    @Test
    fun `a missing table is skipped rather than failing the migration`() {
        migrate()

        assertThat(
            connection.createStatement().use { statement ->
                statement.executeQuery("SELECT to_regclass('public.crypto_withdrawals') IS NULL").use { rows ->
                    rows.next()
                    rows.getBoolean(1)
                }
            },
        ).isTrue()
    }

    companion object {
        private val postgres =
            PostgreSQLContainer("postgres:18-alpine")
                .withDatabaseName("withdrawalfeemigration")
                .withUsername("postgres")
                .withPassword("postgres")
                .apply { start() }
    }
}
