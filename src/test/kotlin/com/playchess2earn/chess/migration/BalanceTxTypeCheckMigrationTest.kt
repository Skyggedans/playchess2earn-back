package com.playchess2earn.chess.migration

import com.playchess2earn.chess.money.BalanceTxType
import org.assertj.core.api.Assertions.assertThat
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.testcontainers.containers.PostgreSQLContainer
import java.sql.Connection
import java.sql.DriverManager

/**
 * The `balance_transactions.type` widenings, run against a real Postgres.
 *
 * Same trap as `notifications.type`, with a worse blast radius. Hibernate writes
 * this CHECK once and never widens it, so a new [BalanceTxType] value whose
 * migration is forgotten makes every insert of it fail — and the thing that fails
 * to be written is a money movement. It has been widened three times
 * (V38/V46/V49) with **no test guarding it at all**; this is that test.
 *
 * Invisible to every other kind of test: `ddl-auto` rebuilds the table without
 * the constraint, so a `@DataJpaTest` happily inserts a value production would
 * reject.
 *
 * Asserted against [BalanceTxType.entries] rather than a hard-coded list on
 * purpose — adding a value without widening the constraint must break HERE.
 * When a new widening lands, point [LATEST_WIDENING] at it; that is the only
 * edit this file should ever need. The chain runs only to V101: V110 alters a
 * tournament table unguarded, which this stub does not have, so the latest
 * widening runs from its own file after it (EG-528, V133; EG-571, V139;
 * EG-667, V150; EG-807, V161; EG-815, V162).
 */
class BalanceTxTypeCheckMigrationTest {
    private lateinit var connection: Connection

    @BeforeEach
    fun setUp() {
        connection = DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password)
        connection.autoCommit = true

        connection.createStatement().use { statement ->
            statement.execute("DROP TABLE IF EXISTS balance_transactions CASCADE")
            statement.execute("DROP TABLE IF EXISTS sponsor_audit_events CASCADE")
            statement.execute("DROP TABLE IF EXISTS sponsor_campaign_events CASCADE")
            statement.execute("DROP TABLE IF EXISTS sponsor_campaigns CASCADE")
            statement.execute("DROP TABLE IF EXISTS sponsor_members CASCADE")
            statement.execute("DROP TABLE IF EXISTS sponsors CASCADE")
            statement.execute("DROP TABLE IF EXISTS notifications CASCADE")
            statement.execute("DROP TABLE IF EXISTS users CASCADE")
            statement.execute("DROP TABLE IF EXISTS flyway_schema_history CASCADE")
        }
    }

    /**
     * Stands in for the Hibernate-managed tables, with only the columns the
     * constraints and the inserts below touch — the migrations recreate the
     * constraints wholesale, so nothing else is load-bearing.
     */
    private fun migrate() {
        connection.createStatement().use { statement ->
            statement.execute("CREATE TABLE users (id bigint PRIMARY KEY)")
            statement.execute("INSERT INTO users (id) VALUES (1)")
            statement.execute(
                """
                CREATE TABLE balance_transactions (
                    id bigserial PRIMARY KEY,
                    user_id bigint NOT NULL REFERENCES users (id),
                    currency varchar(255) NOT NULL DEFAULT 'USD',
                    type varchar(255),
                    amount numeric(19, 2) NOT NULL,
                    balance_after numeric(19, 2) NOT NULL,
                    created_at timestamp,
                    CONSTRAINT balance_transactions_type_check CHECK (type IN ('CRYPTO_DEPOSIT'))
                )
                """.trimIndent(),
            )
            // V87 widens `notifications.type` with a BARE ALTER — unguarded,
            // unlike V86 immediately before it, whose own comment warns that
            // this makes every migration downstream unrunnable in isolation.
            // V87 is already applied in production, so its checksum cannot be
            // touched; the stub is what lets this test reach V90.
            statement.execute("CREATE TABLE notifications (id bigserial PRIMARY KEY, type varchar(255))")
        }

        Flyway
            .configure()
            .dataSource(postgres.jdbcUrl, postgres.username, postgres.password)
            .locations("classpath:db/migration")
            .baselineVersion("84")
            .target("101")
            .load()
            .also { it.baseline() }
            .migrate()

        connection.createStatement().use { statement ->
            statement.execute(javaClass.classLoader.getResource("db/migration/$LATEST_WIDENING")!!.readText())
        }
    }

    private fun insert(type: String): Result<Unit> =
        runCatching {
            connection.createStatement().use { statement ->
                statement.execute(
                    "INSERT INTO balance_transactions (user_id, type, amount, balance_after) " +
                        "VALUES (1, '$type', 1.00, 1.00)",
                )
            }
        }

    @Test
    fun `every balance movement the code can record survives the constraint`() {
        migrate()

        val rejected = BalanceTxType.entries.filter { insert(it.name).isFailure }

        assertThat(rejected)
            .`as`("types the widened CHECK still rejects — these money movements would silently fail")
            .isEmpty()
    }

    @Test
    fun `the two fair-play movements are the ones V86 is for`() {
        migrate()

        listOf(BalanceTxType.FAIRPLAY_CLAWBACK, BalanceTxType.FAIRPLAY_REFUND).forEach { type ->
            assertThat(insert(type.name).isSuccess).`as`("%s", type).isTrue()
        }
    }

    @Test
    fun `the two sponsorship movements are the ones V90 is for`() {
        migrate()

        listOf(BalanceTxType.SPONSORSHIP_SPEND, BalanceTxType.SPONSORSHIP_FEE).forEach { type ->
            assertThat(insert(type.name).isSuccess).`as`("%s", type).isTrue()
        }
    }

    @Test
    fun `the slashed moderator bond is the one V101 is for`() {
        migrate()

        assertThat(insert(BalanceTxType.MODERATOR_BOND_SLASHED.name).isSuccess).isTrue()
    }

    @Test
    fun `the cancel penalty is the one V133 is for`() {
        migrate()

        assertThat(insert(BalanceTxType.CANCEL_PENALTY.name).isSuccess).isTrue()
    }

    @Test
    fun `the returned clawback is the one V139 is for`() {
        migrate()

        assertThat(insert(BalanceTxType.FAIRPLAY_CLAWBACK_RETURN.name).isSuccess).isTrue()
    }

    @Test
    fun `the three fine-pool movements are the ones V150 is for`() {
        migrate()

        listOf(
            BalanceTxType.FAIRPLAY_FINE,
            BalanceTxType.MODERATOR_FEE,
            BalanceTxType.FAIRPLAY_FINE_RETURN,
        ).forEach { type ->
            assertThat(insert(type.name).isSuccess).`as`("%s", type).isTrue()
        }
    }

    @Test
    fun `the AI analysis purchase is the one V161 is for`() {
        migrate()

        assertThat(insert(BalanceTxType.AI_ANALYSIS_PURCHASE.name).isSuccess).isTrue()
    }

    @Test
    fun `a converted promotion bonus is the one V162 is for`() {
        migrate()

        assertThat(insert(BalanceTxType.PROMO_BONUS.name).isSuccess).isTrue()
    }

    @Test
    fun `a returned bond comes back as an ordinary release, like every other`() {
        // Same reason V90 and V97 give for their absent refund values: a
        // bespoke release type is invisible to `heldByUser`.
        assertThat(BalanceTxType.entries.map { it.name }).doesNotContain("MODERATOR_BOND_RETURNED")
    }

    @Test
    fun `a brand's unspent contribution comes back as an ordinary release`() {
        // There is deliberately no SPONSORSHIP_REFUND: heldByUser sums only the
        // two reserve types, so a bespoke release value would be invisible to
        // the "no escrow left" guard every module settling a pot relies on.
        assertThat(BalanceTxType.entries.map { it.name }).doesNotContain("SPONSORSHIP_REFUND")
        assertThat(BalanceTxType.entries).contains(BalanceTxType.GAME_RESERVE_RELEASE)
    }

    @Test
    fun `the constraint is still a constraint`() {
        // A migration that dropped the CHECK and forgot to add it back would pass
        // both tests above.
        migrate()

        assertThat(insert("SOME_TYPE_THAT_IS_NOT_IN_THE_ENUM").isFailure).isTrue()
    }

    companion object {
        /** The newest migration that recreates `balance_transactions_type_check`. */
        private const val LATEST_WIDENING = "V162__promotions.sql"

        private val postgres =
            PostgreSQLContainer("postgres:18-alpine")
                .withDatabaseName("balancetxtypemigration")
                .withUsername("postgres")
                .withPassword("postgres")
                .apply { start() }
    }
}
