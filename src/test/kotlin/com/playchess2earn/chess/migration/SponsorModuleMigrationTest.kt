package com.playchess2earn.chess.migration

import org.assertj.core.api.Assertions.assertThat
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.testcontainers.containers.PostgreSQLContainer
import java.sql.Connection
import java.sql.DriverManager

/**
 * V89, run against a real Postgres.
 *
 * Everything asserted here is something `ddl-auto` cannot build and therefore
 * no `@DataJpaTest` can prove — that slice runs with Flyway off. The load-
 * bearing one is `uq_sponsor_billing`: a PARTIAL unique index is the only way
 * to write "exactly one billing member per brand", and left unproved two racing
 * requests would each set the flag and the brand's escrow would be split across
 * two people's balances with nothing to say which was authoritative.
 *
 * The enum CHECKs are here too. V47 argues against enum CHECKs in general
 * because widening one costs a migration; these four are taken deliberately,
 * because a typo'd status would make a brand spendable or a page public.
 */
class SponsorModuleMigrationTest {
    private lateinit var connection: Connection

    @BeforeEach
    fun setUp() {
        connection = DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password)
        connection.autoCommit = true

        connection.createStatement().use { statement ->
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
    }

    /** Only what the new tables' foreign keys point at. */
    private fun createReferencedTables() {
        connection.createStatement().use { statement ->
            statement.execute("CREATE TABLE users (id bigint PRIMARY KEY)")
            // tournaments.id is a short generated string, not a bigint. Only the
            // columns V91 reads or writes; the rest is Hibernate's.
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
            statement.execute("INSERT INTO tournaments (id, organizer_id) VALUES ('t1', 1), ('t2', 1)")
        }
    }

    private fun migrate() {
        val flyway =
            Flyway
                .configure()
                .dataSource(postgres.jdbcUrl, postgres.username, postgres.password)
                .locations("classpath:db/migration")
                .baselineVersion("88")
                .target("93")
                .load()

        flyway.baseline()
        flyway.migrate()
    }

    private fun exec(sql: String): Result<Unit> =
        runCatching { connection.createStatement().use { it.executeUpdate(sql) }.let { } }

    private fun insertSponsor(
        slug: String = "nordwing",
        name: String = "Nordwing",
        category: String = "AVIATION_TRAVEL",
        status: String = "VERIFIED",
    ): Result<Unit> = exec(
        "INSERT INTO sponsors (slug, name, category, status) VALUES ('$slug', '$name', '$category', '$status')",
    )

    private fun insertMember(
        sponsorId: Int = 1,
        userId: Int = 1,
        role: String = "OWNER",
        isBilling: Boolean = false,
    ): Result<Unit> = exec(
        "INSERT INTO sponsor_members (sponsor_id, user_id, role, is_billing) " +
            "VALUES ($sponsorId, $userId, '$role', $isBilling)",
    )

    private fun insertVisit(
        kind: String = "PAGE",
        visitorKey: String = "abc123",
        day: String = "current_date",
    ): Result<Unit> = exec(
        "INSERT INTO sponsor_visits (sponsor_id, kind, visitor_key, day) " +
            "VALUES (1, '$kind', '$visitorKey', $day)",
    )

    private fun insertCampaign(
        status: String = "DRAFT",
        budget: String = "1000",
        committed: String = "0",
        fundedBy: String = "NULL",
        fundedAt: String = "NULL",
    ): Result<Unit> = exec(
        "INSERT INTO sponsor_campaigns " +
            "(sponsor_id, name, status, prize_boost_budget, committed_boost, funded_by_user_id, funded_at) " +
            "VALUES (1, 'Spring', '$status', $budget, $committed, $fundedBy, $fundedAt)",
    )

    private fun insertCampaignEvent(
        tournamentId: String = "t1",
        boost: String = "500",
        paid: String = "0",
        refunded: String = "0",
    ): Result<Unit> = exec(
        "INSERT INTO sponsor_campaign_events (campaign_id, tournament_id, boost, paid_amount, refunded_amount) " +
            "VALUES (1, '$tournamentId', $boost, $paid, $refunded)",
    )

    @Test
    fun `a brand answers to exactly one address`() {
        createReferencedTables()
        migrate()

        assertThat(insertSponsor(slug = "nordwing").isSuccess).isTrue()
        assertThat(insertSponsor(slug = "nordwing", name = "Nordwing Two").isFailure).isTrue()
        assertThat(insertSponsor(slug = "nordwing-2", name = "Nordwing Two").isSuccess).isTrue()
    }

    @Test
    fun `a status outside the enum is refused`() {
        createReferencedTables()
        migrate()

        assertThat(insertSponsor(status = "APPROVED").isFailure).isTrue()
        assertThat(insertSponsor(status = "VERIFIED").isSuccess).isTrue()
    }

    @Test
    fun `a category outside the policy table is refused`() {
        createReferencedTables()
        migrate()

        assertThat(insertSponsor(category = "ZEPPELIN").isFailure).isTrue()
        assertThat(insertSponsor(category = "CRYPTO_UNVERIFIED").isSuccess).isTrue()
    }

    @Test
    fun `only one member of a brand may hold the budget`() {
        createReferencedTables()
        migrate()
        insertSponsor().getOrThrow()

        assertThat(insertMember(userId = 1, isBilling = true).isSuccess).isTrue()
        assertThat(insertMember(userId = 2, role = "FINANCE", isBilling = true).isFailure).isTrue()
        // A second member who does not hold it is ordinary.
        assertThat(insertMember(userId = 2, role = "MANAGER").isSuccess).isTrue()
    }

    @Test
    fun `the billing index is partial, so another brand keeps its own`() {
        createReferencedTables()
        migrate()
        insertSponsor(slug = "nordwing").getOrThrow()
        insertSponsor(slug = "southwing", name = "Southwing").getOrThrow()

        assertThat(insertMember(sponsorId = 1, userId = 1, isBilling = true).isSuccess).isTrue()
        assertThat(insertMember(sponsorId = 2, userId = 2, isBilling = true).isSuccess).isTrue()
    }

    @Test
    fun `a role that cannot commit money cannot hold it either`() {
        createReferencedTables()
        migrate()
        insertSponsor().getOrThrow()

        assertThat(insertMember(role = "MANAGER", isBilling = true).isFailure).isTrue()
        assertThat(insertMember(role = "ANALYST", isBilling = true).isFailure).isTrue()
        assertThat(insertMember(role = "FINANCE", isBilling = true).isSuccess).isTrue()
    }

    @Test
    fun `the same person joins a brand once`() {
        createReferencedTables()
        migrate()
        insertSponsor().getOrThrow()

        assertThat(insertMember(userId = 1, role = "OWNER").isSuccess).isTrue()
        assertThat(insertMember(userId = 1, role = "ANALYST").isFailure).isTrue()
    }

    @Test
    fun `a campaign cannot commit more than it promised`() {
        createReferencedTables()
        migrate()
        insertSponsor().getOrThrow()

        assertThat(insertCampaign(budget = "1000", committed = "1000").isSuccess).isTrue()
        assertThat(insertCampaign(budget = "1000", committed = "1001").isFailure).isTrue()
    }

    @Test
    fun `a live campaign must name who is carrying the money`() {
        // "Escrow covers 100% of what a campaign advertises" — the database half.
        createReferencedTables()
        migrate()
        insertSponsor().getOrThrow()

        assertThat(insertCampaign(status = "LIVE").isFailure).isTrue()
        assertThat(insertCampaign(status = "LIVE", fundedBy = "1", fundedAt = "now()").isSuccess).isTrue()
    }

    @Test
    fun `one tournament belongs to at most one campaign`() {
        // The double-count guard: a replayed settlement cannot be booked twice.
        createReferencedTables()
        migrate()
        insertSponsor().getOrThrow()
        insertCampaign().getOrThrow()

        assertThat(insertCampaignEvent(tournamentId = "t1").isSuccess).isTrue()
        assertThat(insertCampaignEvent(tournamentId = "t1").isFailure).isTrue()
        assertThat(insertCampaignEvent(tournamentId = "t2").isSuccess).isTrue()
    }

    @Test
    fun `an event cannot pay out and refund more than the brand put in`() {
        createReferencedTables()
        migrate()
        insertSponsor().getOrThrow()
        insertCampaign().getOrThrow()

        assertThat(insertCampaignEvent(boost = "500", paid = "300", refunded = "200").isSuccess).isTrue()
        assertThat(insertCampaignEvent(tournamentId = "t2", boost = "500", paid = "300", refunded = "201").isFailure)
            .isTrue()
    }

    @Test
    fun `a missing tournaments table is skipped rather than failing the migration`() {
        // Replayed from a baseline, as every migration test does, `tournaments`
        // is not there — and a foreign key to a missing table would abort V89
        // and make everything downstream of it unrunnable in isolation.
        connection.createStatement().use { statement ->
            statement.execute("CREATE TABLE users (id bigint PRIMARY KEY)")
        }

        migrate()

        assertThat(
            connection.createStatement().use { statement ->
                statement.executeQuery("SELECT to_regclass('public.sponsors') IS NOT NULL").use { rows ->
                    rows.next()
                    rows.getBoolean(1)
                }
            },
        ).isTrue()
    }

    @Test
    fun `a visitor is counted once per brand, kind and day`() {
        createReferencedTables()
        migrate()
        insertSponsor().getOrThrow()

        assertThat(insertVisit().isSuccess).isTrue()
        assertThat(insertVisit().isFailure).isTrue()
    }

    @Test
    fun `the same visitor tomorrow is a new row`() {
        // Dedup is per day, not for ever. A lifetime key would flatten every
        // bar of the seven-day chart after the first to zero.
        createReferencedTables()
        migrate()
        insertSponsor().getOrThrow()

        assertThat(insertVisit(day = "current_date").isSuccess).isTrue()
        assertThat(insertVisit(day = "current_date + 1").isSuccess).isTrue()
    }

    @Test
    fun `a copy of the code is a separate slot from an open`() {
        createReferencedTables()
        migrate()
        insertSponsor().getOrThrow()

        assertThat(insertVisit(kind = "PAGE").isSuccess).isTrue()
        assertThat(insertVisit(kind = "PERK_COPY").isSuccess).isTrue()
    }

    @Test
    fun `a kind nobody defined is refused`() {
        // In particular REDEMPTION: redeeming happens at the merchant and the
        // platform cannot observe it, so there must be no column that claims to.
        createReferencedTables()
        migrate()
        insertSponsor().getOrThrow()

        assertThat(insertVisit(kind = "REDEMPTION").isFailure).isTrue()
        assertThat(insertVisit(kind = "IMPRESSION").isFailure).isTrue()
    }

    @Test
    fun `the public directory index only covers verified brands`() {
        createReferencedTables()
        migrate()

        val predicate =
            connection.createStatement().use { statement ->
                statement.executeQuery(
                    "SELECT pg_get_expr(indpred, indrelid) FROM pg_index " +
                        "WHERE indexrelid = 'idx_sponsors_public'::regclass",
                ).use { rows ->
                    rows.next()
                    rows.getString(1)
                }
            }

        assertThat(predicate).contains("VERIFIED")
    }

    companion object {
        private val postgres =
            PostgreSQLContainer("postgres:18-alpine")
                .withDatabaseName("sponsormodulemigration")
                .withUsername("postgres")
                .withPassword("postgres")
                .apply { start() }
    }
}
