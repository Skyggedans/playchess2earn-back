package com.playchess2earn.chess.migration

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.testcontainers.containers.PostgreSQLContainer
import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLException

/**
 * V124, run against a real Postgres.
 *
 * `users.email` was unique only as typed, so `Moykine@gmail.com` and
 * `moykine@gmail.com` could be two accounts — and Google sign-in opened the
 * second one for the owner of the first (EG-427). V124 makes `lower(email)`
 * unique, and refuses to run over two rows it would have to choose between:
 * which account survives is a person's call, not a migration's.
 *
 * Its own container rather than `PostgresRepositoryTest`, for the reason
 * `AuthHygieneMigrationTest` gives.
 */
class EmailCaseMigrationTest {
    private lateinit var connection: Connection

    @BeforeEach
    fun setUp() {
        connection = DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password)
        connection.autoCommit = true

        connection.createStatement().use { statement ->
            statement.execute("DROP TABLE IF EXISTS users CASCADE")
            statement.execute("DROP TABLE IF EXISTS flyway_schema_history CASCADE")
        }
    }

    /** `users` as it stands after V123 — unique on the address as typed. */
    private fun createUsers(vararg emails: String) {
        connection.createStatement().use { statement ->
            statement.execute(
                """
                CREATE TABLE users (
                    id       bigint       PRIMARY KEY,
                    email    varchar(255) NOT NULL UNIQUE,
                    nickname varchar(255) NOT NULL UNIQUE
                )
                """.trimIndent(),
            )

            emails.forEachIndexed { index, email ->
                statement.execute("INSERT INTO users (id, email, nickname) VALUES (${index + 1}, '$email', 'player${index + 1}')")
            }
        }
    }

    private fun migrate() {
        val flyway =
            Flyway
                .configure()
                .dataSource(postgres.jdbcUrl, postgres.username, postgres.password)
                .locations("classpath:db/migration")
                .baselineVersion("123")
                .target("124")
                .load()

        flyway.baseline()
        flyway.migrate()
    }

    private fun insert(
        id: Long,
        email: String,
    ) = connection.createStatement().use {
        it.execute("INSERT INTO users (id, email, nickname) VALUES ($id, '$email', 'player$id')")
    }

    private fun emails(): List<String> =
        connection.createStatement().use { statement ->
            statement.executeQuery("SELECT email FROM users ORDER BY id").use { rows ->
                generateSequence { if (rows.next()) rows.getString(1) else null }.toList()
            }
        }

    @Test
    fun `a second account on the same address in another case is refused`() {
        createUsers("Moykine@gmail.com")

        migrate()

        assertThatThrownBy { insert(2, "moykine@gmail.com") }
            .isInstanceOf(SQLException::class.java)
            .hasMessageContaining("uq_users_email_lower")
    }

    @Test
    fun `addresses stored in mixed case are left as they are`() {
        // The lookups compare lower(email), so an old row is found either way;
        // nothing is gained by rewriting what its owner typed.
        createUsers("Moykine@gmail.com", "alex@x.com")

        migrate()

        assertThat(emails()).containsExactly("Moykine@gmail.com", "alex@x.com")
    }

    @Test
    fun `two accounts that differ only by case stop the migration`() {
        createUsers("Alex@x.com", "alex@x.com", "bob@x.com")

        assertThatThrownBy { migrate() }.hasStackTraceContaining("differ only by case")

        // Nothing half-done: both accounts are still there to be merged by hand.
        assertThat(emails()).containsExactly("Alex@x.com", "alex@x.com", "bob@x.com")
    }

    /** A fresh database has no tables yet at this point of a test slice; the migration must not blow up. */
    @Test
    fun `on an empty schema it is a no-op`() {
        migrate()

        connection.createStatement().use { statement ->
            statement.executeQuery("SELECT to_regclass('public.users') IS NULL").use { rows ->
                rows.next()

                assertThat(rows.getBoolean(1)).isTrue()
            }
        }
    }

    companion object {
        private val postgres =
            PostgreSQLContainer("postgres:18-alpine")
                .withDatabaseName("emailcase")
                .withUsername("postgres")
                .withPassword("postgres")
                .apply { start() }
    }
}
