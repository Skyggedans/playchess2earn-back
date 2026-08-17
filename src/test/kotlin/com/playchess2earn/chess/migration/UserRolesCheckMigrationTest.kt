package com.playchess2earn.chess.migration

import org.assertj.core.api.Assertions.assertThat
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.testcontainers.containers.PostgreSQLContainer
import java.sql.Connection
import java.sql.DriverManager

/**
 * V66, run against a real Postgres.
 *
 * The same defect as V62 and V65, with the widest blast radius: without
 * MODERATOR in this constraint nobody can hold the role, so
 * `TribunalModeratorService.moderatorNicknames()` returns nothing, every case is
 * opened with an empty panel, and no case can ever be judged. Nothing logs an
 * error — assigning zero reviewers is not a failure — so the Tribunal simply
 * never decides anything.
 */
class UserRolesCheckMigrationTest {
    private lateinit var connection: Connection

    @BeforeEach
    fun setUp() {
        connection = DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password)
        connection.autoCommit = true

        connection.createStatement().use { statement ->
            statement.execute("DROP TABLE IF EXISTS user_roles CASCADE")
            statement.execute("DROP TABLE IF EXISTS flyway_schema_history CASCADE")
        }
    }

    /** The table as it stands on a database created before MODERATOR existed. */
    private fun createLegacyTable() {
        connection.createStatement().use { statement ->
            statement.execute(
                """
                CREATE TABLE user_roles (
                    user_id bigint NOT NULL,
                    roles   varchar(255) NOT NULL,
                    CONSTRAINT user_roles_roles_check
                        CHECK (roles IN ('ANONYMOUS', 'USER', 'ADMIN'))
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
                .baselineVersion("65")
                .target("66")
                .load()

        flyway.baseline()
        flyway.migrate()
    }

    private fun grant(role: String): Result<Unit> =
        runCatching {
            connection.prepareStatement("INSERT INTO user_roles (user_id, roles) VALUES (1, ?)").use { statement ->
                statement.setString(1, role)
                statement.executeUpdate()
            }
        }

    @Test
    fun `before it runs, nobody can be made a moderator`() {
        // Which is why the Tribunal never assembles a panel.
        createLegacyTable()

        assertThat(grant("MODERATOR").isFailure).isTrue()
    }

    @Test
    fun `it admits every current role`() {
        createLegacyTable()

        migrate()

        for (role in listOf("ANONYMOUS", "USER", "MODERATOR", "ADMIN")) {
            assertThat(grant(role).isSuccess).describedAs("grant of %s", role).isTrue()
        }
    }

    @Test
    fun `it still rejects a role that is not in the enum`() {
        createLegacyTable()

        migrate()

        assertThat(grant("SUPERUSER").isFailure).isTrue()
    }

    @Test
    fun `a missing table is skipped rather than failing the migration`() {
        migrate()

        assertThat(
            connection.createStatement().use { statement ->
                statement.executeQuery("SELECT to_regclass('public.user_roles') IS NULL").use { rows ->
                    rows.next()
                    rows.getBoolean(1)
                }
            },
        ).isTrue()
    }

    companion object {
        private val postgres =
            PostgreSQLContainer("postgres:18-alpine")
                .withDatabaseName("rolesmigration")
                .withUsername("postgres")
                .withPassword("postgres")
                .apply { start() }
    }
}
