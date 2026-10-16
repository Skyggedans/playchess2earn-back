package com.playchess2earn.chess.migration

import com.playchess2earn.chess.sponsor.SponsorConsentPurpose
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.testcontainers.containers.PostgreSQLContainer
import java.sql.Connection
import java.sql.DriverManager

/**
 * The `sponsor_consents.purpose` widening, run against a real Postgres.
 *
 * V99 created the column with an inline CHECK of NEWSLETTER alone, and
 * neither Hibernate nor `ddl-auto` ever widens it, so a prize winner agreeing
 * to a winner badge or a name in media (EG-604) would fail at the insert on
 * every database the chain built.
 *
 * Written against [SponsorConsentPurpose.entries] rather than a list, like
 * `NotificationTypeCheckMigrationTest`: a purpose added without a widening
 * breaks here. When a new widening lands, point [LATEST_WIDENING] at it.
 */
class SponsorConsentPurposeCheckMigrationTest {
    private lateinit var connection: Connection

    @BeforeEach
    fun setUp() {
        connection = DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password)
        connection.autoCommit = true

        connection.createStatement().use { it.execute("DROP TABLE IF EXISTS sponsor_consents CASCADE") }
    }

    /** The table as V99 left it: the CHECK inline, so Postgres names it. */
    private fun createV99Table() {
        connection.createStatement().use { statement ->
            statement.execute(
                """
                CREATE TABLE sponsor_consents (
                    id           BIGSERIAL     PRIMARY KEY,
                    user_id      BIGINT        NOT NULL,
                    sponsor_id   BIGINT        NOT NULL,
                    purpose      VARCHAR(255)  NOT NULL CHECK (purpose IN ('NEWSLETTER')),
                    shares       VARCHAR(200)  NOT NULL,
                    text         VARCHAR(2000) NOT NULL,
                    text_version VARCHAR(40)   NOT NULL,
                    granted_at   TIMESTAMP     NOT NULL,
                    CONSTRAINT uq_sponsor_consents_purpose UNIQUE (user_id, sponsor_id, purpose)
                )
                """.trimIndent(),
            )
        }
    }

    private fun migrate() {
        val script =
            checkNotNull(javaClass.classLoader.getResource("db/migration/$LATEST_WIDENING")) {
                "$LATEST_WIDENING is not on the classpath"
            }.readText()

        connection.createStatement().use { it.execute(script) }
    }

    private fun insert(purpose: String): Result<Unit> =
        runCatching {
            connection
                .prepareStatement(
                    "INSERT INTO sponsor_consents (user_id, sponsor_id, purpose, shares, text, text_version, granted_at) " +
                        "VALUES (1, 1, ?, 'nickname', 'text', 'v', now())",
                ).use { statement ->
                    statement.setString(1, purpose)
                    statement.executeUpdate()
                }
        }

    @Test
    fun `before it runs, a winner's consent cannot be saved`() {
        createV99Table()

        assertThat(insert("WINNER_BADGE").isFailure).isTrue()
    }

    @Test
    fun `it admits every purpose the code can record, the two media ones included`() {
        createV99Table()

        migrate()

        val purposes = (SponsorConsentPurpose.entries.map { it.name } + listOf("WINNER_BADGE", "NAME_IN_MEDIA")).distinct()
        val rejected = purposes.filter { insert(it).isFailure }

        assertThat(rejected).`as`("purposes the widened CHECK still rejects").isEmpty()
    }

    @Test
    fun `the constraint is still a constraint`() {
        createV99Table()

        migrate()

        assertThat(insert("MARKETING").isFailure).isTrue()
    }

    @Test
    fun `run twice it changes nothing, and a missing table is skipped`() {
        migrate()

        createV99Table()
        migrate()
        migrate()

        assertThat(insert("NAME_IN_MEDIA").isSuccess).isTrue()
    }

    companion object {
        /** The newest migration that recreates `sponsor_consents_purpose_check`. */
        private const val LATEST_WIDENING = "V143__sponsor_consent_media_purposes.sql"

        private val postgres =
            PostgreSQLContainer("postgres:18-alpine")
                .withDatabaseName("consentpurposemigration")
                .withUsername("postgres")
                .withPassword("postgres")
                .apply { start() }
    }
}
