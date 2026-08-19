package com.playchess2earn.chess.migration

import org.assertj.core.api.Assertions.assertThat
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.testcontainers.containers.PostgreSQLContainer
import java.sql.Connection
import java.sql.DriverManager

/**
 * V75, run against a real Postgres.
 *
 * The column shipped as numeric(18,4), one scale wider than both the spec and
 * the ledger it feeds. A sub-cent threshold reached `reserveForWithdrawal` as
 * a sub-cent excess, and `available_amount`/`pending_amount` — numeric(19,2) —
 * round that excess independently on each side of the reserve, minting a cent
 * of residue on every trigger that `totalCustodyUsd()` never sees leave. This
 * proves existing rows are rounded rather than left at the old scale, and that
 * the column itself cannot hold more than two decimal places afterwards.
 */
class CryptoAutoWithdrawalThresholdScaleMigrationTest {
    private lateinit var connection: Connection

    @BeforeEach
    fun setUp() {
        connection = DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password)
        connection.autoCommit = true

        connection.createStatement().use { statement ->
            statement.execute("DROP TABLE IF EXISTS crypto_auto_withdrawals CASCADE")
            statement.execute("DROP TABLE IF EXISTS notifications CASCADE")
            statement.execute("DROP TABLE IF EXISTS flyway_schema_history CASCADE")
        }
    }

    /** The table exactly as V71 leaves it — scale 4, no narrower migration applied yet. */
    private fun createLegacyTable() {
        connection.createStatement().use { statement ->
            statement.execute(
                """
                CREATE TABLE crypto_auto_withdrawals (
                    id            bigserial      PRIMARY KEY,
                    user_id       bigint         NOT NULL,
                    enabled       boolean        NOT NULL DEFAULT false,
                    threshold_usd numeric(18, 4) NOT NULL,
                    network       varchar(255)   NOT NULL,
                    token         varchar(255)   NOT NULL,
                    to_address    varchar(255)   NOT NULL
                )
                """.trimIndent(),
            )
        }
    }

    /** V72/V74 both widen notifications_type_check, so both need this to exist. */
    private fun createNotificationsTable() {
        connection.createStatement().use { statement ->
            statement.execute("CREATE TABLE notifications (id bigserial PRIMARY KEY, type varchar(255))")
        }
    }

    private fun insertLegacy(threshold: String) {
        connection.createStatement().use { statement ->
            statement.execute(
                """
                INSERT INTO crypto_auto_withdrawals
                    (user_id, enabled, threshold_usd, network, token, to_address)
                VALUES (1, true, $threshold, 'ETH', 'USDT', '0xdest')
                """.trimIndent(),
            )
        }
    }

    /** Baselined right after V71 (already applied by [createLegacyTable]/[insertLegacy]), through V75. */
    private fun migrate() {
        val flyway =
            Flyway
                .configure()
                .dataSource(postgres.jdbcUrl, postgres.username, postgres.password)
                .locations("classpath:db/migration")
                .baselineVersion("71")
                .target("75")
                .load()

        flyway.baseline()
        flyway.migrate()
    }

    /**
     * Baselined right before V75 itself — no other migration in the chain runs,
     * so this is the only way to genuinely exercise the "table does not exist"
     * branch without V71 creating the table first.
     */
    private fun migrateOnlyV75() {
        val flyway =
            Flyway
                .configure()
                .dataSource(postgres.jdbcUrl, postgres.username, postgres.password)
                .locations("classpath:db/migration")
                .baselineVersion("74")
                .target("75")
                .load()

        flyway.baseline()
        flyway.migrate()
    }

    private fun thresholdOf(userId: Long): String? =
        connection.createStatement().use { statement ->
            statement.executeQuery("SELECT threshold_usd FROM crypto_auto_withdrawals WHERE user_id = $userId").use { rows ->
                rows.next()
                rows.getString(1)
            }
        }

    private fun scale(): Int =
        connection.createStatement().use { statement ->
            statement
                .executeQuery(
                    "SELECT numeric_scale FROM information_schema.columns " +
                        "WHERE table_name = 'crypto_auto_withdrawals' AND column_name = 'threshold_usd'",
                ).use { rows ->
                    rows.next()
                    rows.getInt(1)
                }
        }

    @Test
    fun `before it runs, the column is one scale wider than the ledger`() {
        createLegacyTable()

        assertThat(scale()).isEqualTo(4)
    }

    @Test
    fun `after it runs, the column matches the ledger's own scale`() {
        createLegacyTable()
        createNotificationsTable()

        migrate()

        assertThat(scale()).isEqualTo(2)
    }

    @Test
    fun `an existing sub-cent threshold is rounded up, not left as residue`() {
        createLegacyTable()
        createNotificationsTable()
        insertLegacy("5.0070")

        migrate()

        assertThat(thresholdOf(1)).isEqualTo("5.01")
    }

    @Test
    fun `an existing sub-cent threshold is rounded down when that is closer`() {
        createLegacyTable()
        createNotificationsTable()
        insertLegacy("5.0030")

        migrate()

        assertThat(thresholdOf(1)).isEqualTo("5.00")
    }

    @Test
    fun `a fresh insert past the new scale is rounded by the column itself, not rejected`() {
        // The application layer (CryptoAutoWithdrawalService.save) refuses this
        // before it ever reaches SQL — this pins that the column is also, on
        // its own, incapable of holding a sub-cent value, as a second line of
        // defense for anything that writes here directly.
        createLegacyTable()
        createNotificationsTable()

        migrate()

        connection.createStatement().use { statement ->
            statement.execute(
                """
                INSERT INTO crypto_auto_withdrawals
                    (user_id, enabled, threshold_usd, network, token, to_address)
                VALUES (1, true, 5.003, 'ETH', 'USDT', '0xdest')
                """.trimIndent(),
            )
        }

        assertThat(thresholdOf(1)).isEqualTo("5.00")
    }

    @Test
    fun `a missing table is skipped rather than failing the migration`() {
        migrateOnlyV75()

        assertThat(
            connection.createStatement().use { statement ->
                statement.executeQuery("SELECT to_regclass('public.crypto_auto_withdrawals') IS NULL").use { rows ->
                    rows.next()
                    rows.getBoolean(1)
                }
            },
        ).isTrue()
    }

    companion object {
        private val postgres =
            PostgreSQLContainer("postgres:18-alpine")
                .withDatabaseName("autowithdrawalthresholdscale")
                .withUsername("postgres")
                .withPassword("postgres")
                .apply { start() }
    }
}
