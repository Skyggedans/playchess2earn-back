package com.playchess2earn.chess.migration

import org.assertj.core.api.Assertions.assertThat
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.testcontainers.containers.PostgreSQLContainer
import java.sql.Connection
import java.sql.DriverManager

/**
 * V98, run against a real Postgres.
 *
 * Two of these constraints are load-bearing in a way no `@DataJpaTest` could
 * prove — that slice runs with Flyway off, and `ddl-auto` builds none of them:
 *
 * - `uq_sponsor_mission_claims_player_period` **is** the idempotency mechanism
 *   for a mission payout. Every progress path upserts against it, so two nodes
 *   racing the same tournament-finished event lose to Postgres rather than to a
 *   `findBy` that both saw as empty. Left unproved, a replayed event pays twice.
 * - `ck_sponsor_missions_spend` is the database half of "no mission pays money
 *   it was not funded for".
 *
 * The enum CHECKs are here for the reason V89 gives about its own: a typo'd
 * `template` would smuggle in a mission outside the catalog, and the catalog is
 * the only thing standing between a sponsor and paying for what happens on the
 * board.
 */
class SponsorMissionMigrationTest {
    private lateinit var connection: Connection

    @BeforeEach
    fun setUp() {
        connection = DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password)
        connection.autoCommit = true

        connection.createStatement().use { statement ->
            statement.execute("DROP TABLE IF EXISTS sponsor_mission_claims CASCADE")
            statement.execute("DROP TABLE IF EXISTS sponsor_missions CASCADE")
            statement.execute("DROP TABLE IF EXISTS sponsor_visits CASCADE")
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

        connection.createStatement().use { statement ->
            statement.execute("CREATE TABLE users (id bigint PRIMARY KEY)")
            statement.execute(
                """
                CREATE TABLE tournaments (
                    id             varchar(16) PRIMARY KEY,
                    organizer_id   bigint NOT NULL,
                    sponsor_amount numeric(19, 2) NOT NULL DEFAULT 0,
                    starts_at      timestamp
                )
                """.trimIndent(),
            )
            statement.execute("INSERT INTO users (id) VALUES (1), (2), (3)")
            statement.execute("INSERT INTO tournaments (id, organizer_id) VALUES ('t1', 1)")
        }

        migrate()
        seed()
    }

    @Test
    fun `one player cannot hold two once-per-player claims on a mission`() {
        // The sentinel period is a real date, not null: Postgres treats nulls as
        // distinct in a unique index, so a nullable column would make "once"
        // mean "any number of times".
        assertThat(insertClaim(userId = 1, period = "DATE '1970-01-01'").isSuccess).isTrue()
        assertThat(insertClaim(userId = 1, period = "DATE '1970-01-01'").isFailure).isTrue()

        // A different player on the same mission is untouched.
        assertThat(insertClaim(userId = 2, period = "DATE '1970-01-01'").isSuccess).isTrue()
    }

    @Test
    fun `a per-day mission takes one claim per player per day and no more`() {
        assertThat(insertClaim(userId = 1, period = "DATE '2026-08-24'").isSuccess).isTrue()
        assertThat(insertClaim(userId = 1, period = "DATE '2026-08-24'").isFailure).isTrue()
        assertThat(insertClaim(userId = 1, period = "DATE '2026-08-25'").isSuccess).isTrue()
    }

    @Test
    fun `a mission cannot pay out more than it was funded for`() {
        assertThat(exec("UPDATE sponsor_missions SET paid = 400").isSuccess).isTrue()
        assertThat(exec("UPDATE sponsor_missions SET paid = 401").isFailure).isTrue()
        assertThat(exec("UPDATE sponsor_missions SET paid = 300, refunded = 101").isFailure).isTrue()
    }

    @Test
    fun `a campaign cannot promise missions more than it set aside for them`() {
        assertThat(exec("UPDATE sponsor_campaigns SET committed_missions = 400").isSuccess).isTrue()
        assertThat(exec("UPDATE sponsor_campaigns SET committed_missions = 401").isFailure).isTrue()
    }

    @Test
    fun `a template outside the catalog is refused by the database`() {
        assertThat(insertMission(template = "WIN_WITH_THE_SCANDINAVIAN").isFailure).isTrue()
        assertThat(insertMission(template = "FINISH_EVENT").isSuccess).isTrue()
    }

    @Test
    fun `a reward type nobody can pay is refused by the database`() {
        assertThat(insertMission(rewardType = "BITCOIN").isFailure).isTrue()
        assertThat(insertMission(rewardType = "CASH").isSuccess).isTrue()
    }

    @Test
    fun `a claim state outside the machine is refused`() {
        assertThat(insertClaim(state = "HIDDEN").isFailure).isTrue()
        assertThat(insertClaim(state = "CLAIMABLE").isSuccess).isTrue()
    }

    @Test
    fun `a paid claim must say what it paid and when`() {
        // Catches a payment booked against a row that never became claimable.
        assertThat(insertClaim(state = "PAID", amount = "0", paidAt = "NULL").isFailure).isTrue()
        assertThat(insertClaim(state = "PAID", amount = "2", paidAt = "NULL").isFailure).isTrue()
        assertThat(insertClaim(state = "PAID", amount = "2", paidAt = "now()").isSuccess).isTrue()
    }

    private fun migrate() {
        val flyway = Flyway
            .configure()
            .dataSource(postgres.jdbcUrl, postgres.username, postgres.password)
            .locations("classpath:db/migration")
            .baselineVersion("88")
            .target("98")
            .load()

        flyway.baseline()
        flyway.migrate()
    }

    private fun seed() {
        exec("INSERT INTO sponsors (slug, name, category, status) VALUES ('nordwing', 'Nordwing', 'TECH', 'VERIFIED')").getOrThrow()
        exec(
            "INSERT INTO sponsor_campaigns (sponsor_id, name, status, prize_boost_budget, mission_budget) " +
                "VALUES (1, 'Spring', 'DRAFT', 1000, 400)",
        ).getOrThrow()
        exec(
            "INSERT INTO sponsor_missions (campaign_id, template, status, reward_type, reward_amount, total_budget) " +
                "VALUES (1, 'FINISH_EVENT', 'ACTIVE', 'CASH', 2, 400)",
        ).getOrThrow()
    }

    private fun insertMission(
        template: String = "FINISH_EVENT",
        rewardType: String = "CASH",
    ): Result<Unit> = exec(
        "INSERT INTO sponsor_missions (campaign_id, template, status, reward_type, reward_amount, total_budget) " +
            "VALUES (1, '$template', 'ACTIVE', '$rewardType', 2, 10)",
    )

    private fun insertClaim(
        userId: Int = 1,
        period: String = "DATE '1970-01-01'",
        state: String = "ACTIVE",
        amount: String = "0",
        paidAt: String = "NULL",
    ): Result<Unit> = exec(
        "INSERT INTO sponsor_mission_claims (mission_id, user_id, period, state, amount, paid_at) " +
            "VALUES (1, $userId, $period, '$state', $amount, $paidAt)",
    )

    private fun exec(sql: String): Result<Unit> =
        runCatching { connection.createStatement().use { it.executeUpdate(sql) }.let { } }

    companion object {
        private val postgres = PostgreSQLContainer("postgres:18-alpine")
            .withDatabaseName("sponsormissionmigration")
            .withUsername("postgres")
            .withPassword("postgres")
            .apply { start() }
    }
}
