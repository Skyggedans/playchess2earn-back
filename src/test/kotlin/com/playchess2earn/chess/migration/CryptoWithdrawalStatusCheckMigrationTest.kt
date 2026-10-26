package com.playchess2earn.chess.migration

import com.playchess2earn.chess.crypto.CryptoWithdrawalStatus
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.testcontainers.containers.PostgreSQLContainer
import java.sql.Connection
import java.sql.DriverManager

/**
 * V140, run against a real Postgres on the table as V37 left it (EG-586).
 *
 * Hibernate writes the status CHECK once and never widens it, so without this
 * migration the first CANCELLED or AWAITING_KYC row a later slice writes would
 * fail at the insert. The one-waiting-request rule is a partial unique index,
 * which the entity cannot declare, so the database is the only place it can be
 * tested.
 */
class CryptoWithdrawalStatusCheckMigrationTest {
    private lateinit var connection: Connection

    @BeforeEach
    fun setUp() {
        connection = DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password)
        connection.autoCommit = true

        connection.createStatement().use { statement ->
            statement.execute("DROP TABLE IF EXISTS crypto_withdrawals CASCADE")
            statement.execute("DROP TABLE IF EXISTS kyc_documents CASCADE")
        }
    }

    /** The table exactly as V37 declared it: the status CHECK inline, so Postgres named it. */
    private fun createLegacyTable() {
        connection.createStatement().use { statement ->
            statement.execute(
                """
                CREATE TABLE crypto_withdrawals (
                    id               bigserial PRIMARY KEY,
                    user_id          bigint NOT NULL,
                    network          varchar(255) NOT NULL,
                    token            varchar(255) NOT NULL,
                    to_address       varchar(64) NOT NULL,
                    amount           numeric(36, 18) NOT NULL,
                    amount_usd       numeric(18, 4) NOT NULL,
                    fee_usd          numeric(18, 4) NOT NULL,
                    total_charge_usd numeric(18, 4) NOT NULL,
                    status           varchar(255) NOT NULL
                        CHECK (status IN ('REQUESTED', 'APPROVED', 'PROCESSING', 'COMPLETED', 'REJECTED', 'FAILED')),
                    submitted_at     timestamp,
                    created_at       timestamp,
                    updated_at       timestamp
                )
                """.trimIndent(),
            )
            statement.execute("CREATE TABLE kyc_documents (id bigserial PRIMARY KEY)")
        }
    }

    private fun migrate() {
        connection.createStatement().use { statement ->
            statement.execute(javaClass.classLoader.getResource("db/migration/$MIGRATION")!!.readText())
        }
    }

    private fun insert(
        userId: Long,
        status: String,
        createdAt: String = "2026-01-01 10:00:00",
        updatedAt: String = "2026-01-02 11:00:00",
    ): Result<Unit> =
        runCatching {
            connection.createStatement().use { statement ->
                statement.execute(
                    """
                    INSERT INTO crypto_withdrawals
                        (user_id, network, token, to_address, amount, amount_usd, fee_usd, total_charge_usd,
                         status, created_at, updated_at)
                    VALUES ($userId, 'ETH', 'USDT', '0xdest', 1, 1, 0, 1, '$status', '$createdAt', '$updatedAt')
                    """.trimIndent(),
                )
            }
        }

    private fun stamp(
        column: String,
        status: String,
    ): String? =
        connection.createStatement().use { statement ->
            statement.executeQuery("SELECT $column FROM crypto_withdrawals WHERE status = '$status'").use { rows ->
                rows.next()
                rows.getString(1)
            }
        }

    @Test
    fun `the status CHECK admits exactly CryptoWithdrawalStatus entries`() {
        createLegacyTable()
        migrate()

        val rejected = CryptoWithdrawalStatus.entries.filter { insert(1, it.name).isFailure }
        // Each insert above used user 1; the partial index may only refuse a second AWAITING_KYC,
        // and there is only one of those, so every entry must have gone in.
        assertThat(rejected).isEmpty()

        val definition =
            connection.createStatement().use { statement ->
                statement
                    .executeQuery(
                        "SELECT pg_get_constraintdef(oid) FROM pg_constraint " +
                            "WHERE conname = 'crypto_withdrawals_status_check'",
                    ).use { rows ->
                        rows.next()
                        rows.getString(1)
                    }
            }
        val listed = Regex("'([A-Z_]+)'").findAll(definition).map { it.groupValues[1] }.toSet()

        assertThat(listed).isEqualTo(CryptoWithdrawalStatus.entries.map { it.name }.toSet())
    }

    @Test
    fun `the constraint still refuses a status that does not exist`() {
        createLegacyTable()
        migrate()

        assertThat(insert(1, "SOME_STATUS_THAT_IS_NOT_IN_THE_ENUM").isFailure).isTrue()
    }

    @Test
    fun `the database refuses a second waiting withdrawal for one account`() {
        createLegacyTable()
        migrate()

        assertThat(insert(1, "AWAITING_KYC").isSuccess).isTrue()
        assertThat(insert(1, "AWAITING_KYC").isFailure).isTrue()

        // Another account may wait too, and one account may have other requests next to its waiting one.
        assertThat(insert(2, "AWAITING_KYC").isSuccess).isTrue()
        assertThat(insert(1, "REQUESTED").isSuccess).isTrue()
    }

    @Test
    fun `only completed rows get a completion time and only queued rows a queue time from the backfill`() {
        createLegacyTable()
        insert(1, "COMPLETED").getOrThrow()
        insert(2, "REQUESTED").getOrThrow()
        insert(3, "REJECTED").getOrThrow()
        migrate()

        assertThat(stamp("completed_at", "COMPLETED")).isEqualTo("2026-01-02 11:00:00")
        assertThat(stamp("queued_at", "REQUESTED")).isEqualTo("2026-01-01 10:00:00")
        assertThat(stamp("completed_at", "REQUESTED")).isNull()
        assertThat(stamp("queued_at", "COMPLETED")).isNull()
        assertThat(stamp("completed_at", "REJECTED")).isNull()
        assertThat(stamp("queued_at", "REJECTED")).isNull()
    }

    @Test
    fun `running it twice changes nothing`() {
        createLegacyTable()
        insert(1, "COMPLETED").getOrThrow()
        migrate()
        migrate()

        assertThat(stamp("completed_at", "COMPLETED")).isEqualTo("2026-01-02 11:00:00")
    }

    @Test
    fun `a KYC document gains a file name`() {
        createLegacyTable()
        migrate()

        connection.createStatement().use { statement ->
            statement.execute("INSERT INTO kyc_documents (file_name) VALUES ('passport.jpg')")
        }
    }

    companion object {
        private const val MIGRATION = "V140__withdrawal_cancel_and_kyc_retake.sql"

        private val postgres =
            PostgreSQLContainer("postgres:18-alpine")
                .withDatabaseName("withdrawalstatusmigration")
                .withUsername("postgres")
                .withPassword("postgres")
                .apply { start() }
    }
}
