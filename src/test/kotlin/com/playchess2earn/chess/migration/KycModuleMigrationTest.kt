package com.playchess2earn.chess.migration

import org.assertj.core.api.Assertions.assertThat
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.testcontainers.containers.PostgreSQLContainer
import java.sql.Connection
import java.sql.DriverManager

/**
 * V105, run against a real Postgres.
 *
 * The partial unique indexes are the reason this exists. Hibernate cannot
 * express them, so ddl-auto builds both tables without them and no @DataJpaTest
 * can prove any of this. What they enforce is not a nicety: "which attempt is
 * this upload for" and "is this account verified" must each have exactly one
 * answer under concurrency, and the withdrawal allowance stops reading an
 * account's history on the strength of the second one.
 */
class KycModuleMigrationTest {
    private lateinit var connection: Connection

    @BeforeEach
    fun setUp() {
        connection = DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password)
        connection.autoCommit = true

        connection.createStatement().use { statement ->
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
                .target("105")
                .load()

        flyway.baseline()
        flyway.migrate()
    }

    private fun insertVerification(
        userId: Long,
        status: String,
        decidedAt: String = if (status in listOf("APPROVED", "REJECTED")) "now()" else "NULL",
    ) = runCatching {
        connection.createStatement().use { statement ->
            statement.execute(
                """
                INSERT INTO kyc_verifications (user_id, status, decided_at)
                VALUES ($userId, '$status', $decidedAt)
                """.trimIndent(),
            )
        }
    }

    private fun verificationId(userId: Long, status: String): Long =
        connection.createStatement().use { statement ->
            statement.executeQuery(
                "SELECT id FROM kyc_verifications WHERE user_id = $userId AND status = '$status' LIMIT 1",
            ).use {
                it.next()
                it.getLong(1)
            }
        }

    private fun insertDocument(verificationId: Long, kind: String, status: String = "UPLOADED") = runCatching {
        connection.createStatement().use { statement ->
            statement.execute(
                """
                INSERT INTO kyc_documents (verification_id, kind, status, content_type, size_bytes)
                VALUES ($verificationId, '$kind', '$status', 'image/jpeg', 1024)
                """.trimIndent(),
            )
        }
    }

    @Test
    fun `an account may have only one attempt open at a time`() {
        assertThat(insertVerification(1, "DRAFT").isSuccess).isTrue()
        assertThat(insertVerification(1, "PENDING").isFailure).isTrue()
    }

    @Test
    fun `another account's open attempt does not collide`() {
        assertThat(insertVerification(1, "DRAFT").isSuccess).isTrue()
        assertThat(insertVerification(2, "DRAFT").isSuccess).isTrue()
    }

    @Test
    fun `refused attempts pile up without ever colliding`() {
        // The index has to be partial. A plain unique index on user_id would
        // make a second attempt impossible after the first refusal, which is
        // exactly the case the product is built around.
        assertThat(insertVerification(1, "REJECTED").isSuccess).isTrue()
        assertThat(insertVerification(1, "REJECTED").isSuccess).isTrue()
        assertThat(insertVerification(1, "DRAFT").isSuccess).isTrue()
    }

    @Test
    fun `an account may be approved only once, ever`() {
        assertThat(insertVerification(1, "APPROVED").isSuccess).isTrue()
        assertThat(insertVerification(1, "APPROVED").isFailure).isTrue()
    }

    @Test
    fun `a decision without its date is refused`() {
        assertThat(insertVerification(1, "APPROVED", decidedAt = "NULL").isFailure).isTrue()
        assertThat(insertVerification(1, "REJECTED", decidedAt = "NULL").isFailure).isTrue()
    }

    @Test
    fun `an undecided attempt carrying a decision date is refused`() {
        assertThat(insertVerification(1, "DRAFT", decidedAt = "now()").isFailure).isTrue()
        assertThat(insertVerification(1, "PENDING", decidedAt = "now()").isFailure).isTrue()
    }

    @Test
    fun `a status outside the enum is refused`() {
        assertThat(insertVerification(1, "ACCEPTED").isFailure).isTrue()
    }

    @Test
    fun `one attempt carries at most one document of each kind`() {
        insertVerification(1, "DRAFT")

        val id = verificationId(1, "DRAFT")

        assertThat(insertDocument(id, "ID_DOCUMENT").isSuccess).isTrue()
        assertThat(insertDocument(id, "SELFIE").isSuccess).isTrue()
        assertThat(insertDocument(id, "ID_DOCUMENT").isFailure).isTrue()
    }

    @Test
    fun `a document kind outside the enum is refused`() {
        insertVerification(1, "DRAFT")

        assertThat(insertDocument(verificationId(1, "DRAFT"), "PROOF_OF_ADDRESS").isFailure).isTrue()
    }

    @Test
    fun `a purged document keeps its row and loses its key`() {
        // The retention sweep nulls the key rather than deleting the row, so
        // the column has to allow it.
        insertVerification(1, "DRAFT")
        insertDocument(verificationId(1, "DRAFT"), "SELFIE")

        val updated =
            connection.createStatement().use {
                it.executeUpdate("UPDATE kyc_documents SET object_key = NULL, purged_at = now()")
            }

        assertThat(updated).isEqualTo(1)
    }

    companion object {
        private val postgres =
            PostgreSQLContainer("postgres:18-alpine")
                .withDatabaseName("kycmigration")
                .withUsername("postgres")
                .withPassword("postgres")
                .apply { start() }
    }
}
