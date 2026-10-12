package com.playchess2earn.chess.migration

import org.assertj.core.api.Assertions.assertThat
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.testcontainers.containers.PostgreSQLContainer
import java.sql.Connection
import java.sql.DriverManager
import java.sql.ResultSet

/**
 * V137, run against a real Postgres.
 *
 * "The newest" KYC attempt and withdrawal code are read by created_at since
 * EG-513, and until EG-513 an update through an entity could null it: a
 * rebuilt copy saved without it merged NULL over it. V137 dates those rows
 * from what they kept, and indexes the attempts by account and time.
 *
 * Its own container rather than `PostgresRepositoryTest`, for the reason
 * `AuthHygieneMigrationTest` gives.
 */
class CreatedAtRepairMigrationTest {
    private lateinit var connection: Connection

    @BeforeEach
    fun setUp() {
        connection = DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password)
        connection.autoCommit = true

        connection.createStatement().use { statement ->
            statement.execute("DROP TABLE IF EXISTS kyc_verifications CASCADE")
            statement.execute("DROP TABLE IF EXISTS crypto_withdrawal_confirmations CASCADE")
            statement.execute("DROP TABLE IF EXISTS flyway_schema_history CASCADE")
        }
    }

    /** The two tables as V136 leaves them, with rows an update nulled and rows it did not. */
    private fun createTables() {
        connection.createStatement().use { statement ->
            statement.execute(
                """
                CREATE TABLE kyc_verifications (
                    id           bigint       PRIMARY KEY,
                    user_id      bigint       NOT NULL,
                    status       varchar(255) NOT NULL,
                    submitted_at timestamp(6),
                    decided_at   timestamp(6),
                    created_at   timestamp(6),
                    updated_at   timestamp(6)
                )
                """.trimIndent(),
            )
            statement.execute(
                """
                CREATE TABLE crypto_withdrawal_confirmations (
                    id          bigint       PRIMARY KEY,
                    user_id     bigint       NOT NULL,
                    expires_at  timestamp(6) NOT NULL,
                    consumed_at timestamp(6),
                    created_at  timestamp(6),
                    updated_at  timestamp(6)
                )
                """.trimIndent(),
            )
            statement.execute(
                """
                INSERT INTO kyc_verifications (id, user_id, status, submitted_at, decided_at, created_at, updated_at) VALUES
                    (1, 7, 'REJECTED', timestamp '2026-09-01 10:00', timestamp '2026-09-02 10:00', NULL, timestamp '2026-09-02 10:00'),
                    (2, 7, 'DRAFT',    NULL,                         NULL,                         timestamp '2026-09-03 09:00', timestamp '2026-09-03 09:00'),
                    (3, 8, 'PENDING',  timestamp '2026-09-04 12:00', NULL,                         NULL, timestamp '2026-09-04 12:00')
                """.trimIndent(),
            )
            statement.execute(
                """
                INSERT INTO crypto_withdrawal_confirmations (id, user_id, expires_at, consumed_at, created_at, updated_at) VALUES
                    (1, 7, timestamp '2026-09-05 10:10', timestamp '2026-09-05 10:02', NULL, timestamp '2026-09-05 10:02'),
                    (2, 7, timestamp '2026-09-05 11:10', NULL,                         timestamp '2026-09-05 11:00', timestamp '2026-09-05 11:00'),
                    (3, 8, timestamp '2026-09-05 12:10', NULL,                         NULL, NULL)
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
                .baselineVersion("136")
                .target("137")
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
                rows.next()

                read(rows)
            }
        }

    private fun createdAt(
        table: String,
        id: Long,
    ): String? = query("SELECT created_at::text FROM $table WHERE id = $id") { it.getString(1) }

    @Test
    fun `an attempt whose created_at an update nulled is dated by its submission, and the rest are left alone`() {
        createTables()

        migrate()

        assertThat(createdAt("kyc_verifications", 1)).isEqualTo("2026-09-01 10:00:00")
        assertThat(createdAt("kyc_verifications", 2)).isEqualTo("2026-09-03 09:00:00")
        assertThat(createdAt("kyc_verifications", 3)).isEqualTo("2026-09-04 12:00:00")
    }

    @Test
    fun `a code whose created_at an update nulled is dated by its last write, else its expiry`() {
        createTables()

        migrate()

        assertThat(createdAt("crypto_withdrawal_confirmations", 1)).isEqualTo("2026-09-05 10:02:00")
        assertThat(createdAt("crypto_withdrawal_confirmations", 2)).isEqualTo("2026-09-05 11:00:00")
        assertThat(createdAt("crypto_withdrawal_confirmations", 3)).isEqualTo("2026-09-05 12:10:00")
    }

    @Test
    fun `an account's attempts are indexed by account and time`() {
        createTables()

        migrate()

        assertThat(
            query("SELECT indexdef FROM pg_indexes WHERE indexname = 'idx_kyc_verifications_user'") { it.getString(1) },
        ).endsWith("(user_id, created_at)")
    }

    /** A fresh database has no tables yet; the migration must not blow up. */
    @Test
    fun `on an empty schema it is a no-op`() {
        migrate()

        assertThat(query("SELECT to_regclass('public.kyc_verifications') IS NULL") { it.getBoolean(1) }).isTrue()
    }

    companion object {
        private val postgres =
            PostgreSQLContainer("postgres:18-alpine")
                .withDatabaseName("createdatrepair")
                .withUsername("postgres")
                .withPassword("postgres")
                .apply { start() }
    }
}
