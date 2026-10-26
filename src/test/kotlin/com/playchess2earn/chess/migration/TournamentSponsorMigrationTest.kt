package com.playchess2earn.chess.migration

import org.assertj.core.api.Assertions.assertThat
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.testcontainers.containers.PostgreSQLContainer
import java.sql.Connection
import java.sql.DriverManager

/**
 * V91 and V92, run against a real Postgres.
 *
 * The load-bearing assertion is the ordering one. Sponsored tournaments already
 * exist and their contribution came off the organizer, so V91's CHECK — no
 * sponsor money without somebody to charge — can only be added *after* the
 * backfill names the organizer as the historical funder. Applied first it would
 * abort on every one of those rows, and every migration after it would become
 * unrunnable in isolation.
 *
 * None of this is visible to a `@DataJpaTest`: that slice runs with Flyway off
 * and `ddl-auto` builds the columns without either the CHECK or the backfill.
 */
class TournamentSponsorMigrationTest {
    private lateinit var connection: Connection

    @BeforeEach
    fun setUp() {
        connection = DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password)
        connection.autoCommit = true

        connection.createStatement().use { statement ->
            statement.execute("DROP TABLE IF EXISTS sponsor_settlements CASCADE")
            statement.execute("DROP TABLE IF EXISTS sponsor_audit_events CASCADE")
            statement.execute("DROP TABLE IF EXISTS sponsor_campaign_events CASCADE")
            statement.execute("DROP TABLE IF EXISTS sponsor_campaigns CASCADE")
            statement.execute("DROP TABLE IF EXISTS sponsor_members CASCADE")
            statement.execute("DROP TABLE IF EXISTS sponsors CASCADE")
            statement.execute("DROP TABLE IF EXISTS tournaments CASCADE")
            statement.execute("DROP TABLE IF EXISTS users CASCADE")
            statement.execute("DROP TABLE IF EXISTS flyway_schema_history CASCADE")
        }
    }

    /**
     * `tournaments` as it stands before V91, with only the columns these
     * migrations read or write.
     */
    private fun createSchema() {
        connection.createStatement().use { statement ->
            statement.execute("CREATE TABLE users (id bigint PRIMARY KEY)")
            statement.execute("INSERT INTO users (id) VALUES (1), (2)")
            statement.execute(
                """
                CREATE TABLE tournaments (
                    id             varchar(16) PRIMARY KEY,
                    organizer_id   bigint NOT NULL REFERENCES users (id),
                    sponsor_name   varchar(255),
                    sponsor_amount numeric(19, 2) NOT NULL DEFAULT 0,
                    starts_at      timestamp
                )
                """.trimIndent(),
            )
        }
    }

    private fun insertLegacyTournament(id: String, organizerId: Int, boost: String) {
        connection.createStatement().use { statement ->
            statement.executeUpdate(
                "INSERT INTO tournaments (id, organizer_id, sponsor_name, sponsor_amount, starts_at) " +
                    "VALUES ('$id', $organizerId, 'NORDWING', $boost, now())",
            )
        }
    }

    private fun migrate() {
        Flyway
            .configure()
            .dataSource(postgres.jdbcUrl, postgres.username, postgres.password)
            .locations("classpath:db/migration")
            .baselineVersion("88")
            .target("92")
            .load()
            .also { it.baseline() }
            .migrate()
    }

    private fun exec(sql: String): Result<Unit> =
        runCatching { connection.createStatement().use { it.executeUpdate(sql) }.let { } }

    private fun query(sql: String): String? =
        connection.createStatement().use { statement ->
            statement.executeQuery(sql).use { rows ->
                if (rows.next()) rows.getString(1) else null
            }
        }

    @Test
    fun `every tournament that already had sponsor money gets a funder`() {
        // The whole reason the backfill runs before the CHECK.
        createSchema()
        insertLegacyTournament("t1", organizerId = 1, boost = "300")
        insertLegacyTournament("t2", organizerId = 2, boost = "500")

        migrate()

        assertThat(query("SELECT sponsor_funder_user_id FROM tournaments WHERE id = 't1'")).isEqualTo("1")
        assertThat(query("SELECT sponsor_funder_user_id FROM tournaments WHERE id = 't2'")).isEqualTo("2")
    }

    @Test
    fun `a tournament with no sponsor money is left alone`() {
        createSchema()
        connection.createStatement().use {
            it.executeUpdate("INSERT INTO tournaments (id, organizer_id) VALUES ('t3', 1)")
        }

        migrate()

        assertThat(query("SELECT sponsor_funder_user_id FROM tournaments WHERE id = 't3'")).isNull()
    }

    @Test
    fun `sponsor money with nobody to charge is refused`() {
        createSchema()
        migrate()

        assertThat(
            exec(
                "INSERT INTO tournaments (id, organizer_id, sponsor_name, sponsor_amount) " +
                    "VALUES ('t9', 1, 'NORDWING', 300)",
            ).isFailure,
        ).isTrue()

        assertThat(
            exec(
                "INSERT INTO tournaments (id, organizer_id, sponsor_name, sponsor_amount, sponsor_funder_user_id) " +
                    "VALUES ('t9', 1, 'NORDWING', 300, 1)",
            ).isSuccess,
        ).isTrue()
    }

    @Test
    fun `a credit-only sponsor needs no funder`() {
        // An organizer thanking a brand that has no account here.
        createSchema()
        migrate()

        assertThat(
            exec(
                "INSERT INTO tournaments (id, organizer_id, sponsor_name, sponsor_amount) " +
                    "VALUES ('t8', 1, 'NORDWING', 0)",
            ).isSuccess,
        ).isTrue()
    }

    @Test
    fun `the brand's event index only covers sponsored rows`() {
        createSchema()
        migrate()

        val predicate =
            query(
                "SELECT pg_get_expr(indpred, indrelid) FROM pg_index " +
                    "WHERE indexrelid = 'idx_tournaments_sponsor'::regclass",
            )

        assertThat(predicate).contains("sponsor_id")
    }

    @Test
    fun `a receipt that does not balance is refused`() {
        // promised = paid + refunded, always. A receipt that does not add up is
        // a bug, not a rounding artifact.
        createSchema()
        migrate()
        exec("INSERT INTO sponsors (slug, name, category, status) VALUES ('nordwing', 'N', 'TECH', 'VERIFIED')").getOrThrow()

        assertThat(insertReceipt(promised = "500", paid = "400", refunded = "100").isSuccess).isTrue()
        assertThat(
            insertReceipt(tournamentId = "t5", promised = "500", paid = "400", refunded = "50").isFailure,
        ).isTrue()
    }

    @Test
    fun `one tournament gets one receipt`() {
        createSchema()
        migrate()
        exec("INSERT INTO sponsors (slug, name, category, status) VALUES ('nordwing', 'N', 'TECH', 'VERIFIED')").getOrThrow()

        assertThat(insertReceipt().isSuccess).isTrue()
        assertThat(insertReceipt().isFailure).isTrue()
    }

    private fun insertReceipt(
        tournamentId: String = "t4",
        promised: String = "500",
        paid: String = "400",
        refunded: String = "100",
    ): Result<Unit> = exec(
        "INSERT INTO sponsor_settlements " +
            "(sponsor_id, tournament_id, funder_user_id, boost_promised, boost_paid, boost_refunded, paid_at) " +
            "VALUES (1, '$tournamentId', 1, $promised, $paid, $refunded, now())",
    )

    companion object {
        private val postgres =
            PostgreSQLContainer("postgres:18-alpine")
                .withDatabaseName("tournamentsponsormigration")
                .withUsername("postgres")
                .withPassword("postgres")
                .apply { start() }
    }
}
