package com.playchess2earn.chess.migration

import com.playchess2earn.chess.notification.NotificationType
import org.assertj.core.api.Assertions.assertThat
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.testcontainers.containers.PostgreSQLContainer
import java.sql.Connection
import java.sql.DriverManager

/**
 * The `notifications.type` widenings, run against a real Postgres.
 *
 * `notifications.type` carries a CHECK constraint that Hibernate wrote once and
 * never widens again, so every new enum value needs a migration or its insert
 * fails and the notification is silently never delivered. That failure mode has
 * cost this project eleven previous migrations
 * (V13/V14/V15/V20/V21/V29/V50/V72/V74/V79/V81/V139) and it is invisible to every other kind
 * of test: `ddl-auto` rebuilds the table without the constraint, so a
 * `@DataJpaTest` happily inserts a value production would reject.
 *
 * The assertion is written against [NotificationType.entries] rather than a
 * hard-coded list on purpose — adding a value without widening the constraint
 * must break here, which is the whole point. When a new widening lands, point
 * [LATEST_WIDENING] at it; that is the only edit this file should ever need.
 * The chain runs only to V107: V110 alters a tournament table unguarded, which
 * this stub does not have, so the latest widening runs from its own file after
 * it (EG-571, V139), as `BalanceTxTypeCheckMigrationTest` runs its own.
 */
class NotificationTypeCheckMigrationTest {
    private lateinit var connection: Connection

    @BeforeEach
    fun setUp() {
        connection = DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password)
        connection.autoCommit = true

        connection.createStatement().use { statement ->
            statement.execute("DROP TABLE IF EXISTS notifications CASCADE")
            statement.execute("DROP TABLE IF EXISTS users CASCADE")
            statement.execute("DROP TABLE IF EXISTS flyway_schema_history CASCADE")
        }
    }

    /**
     * Stands in for the Hibernate-managed table. Only the columns the
     * constraint and the inserts below touch — the migration recreates the
     * constraint wholesale, so nothing else is load-bearing.
     */
    private fun migrate() {
        connection.createStatement().use { statement ->
            statement.execute("CREATE TABLE users (id bigint PRIMARY KEY)")
            statement.execute("INSERT INTO users (id) VALUES (1)")
            statement.execute(
                """
                CREATE TABLE notifications (
                    id bigserial PRIMARY KEY,
                    type varchar(255),
                    to_user_id bigint NOT NULL REFERENCES users (id),
                    read boolean NOT NULL DEFAULT false,
                    created_at timestamp,
                    CONSTRAINT notifications_type_check CHECK (type IN ('INVITE_TO_GAME'))
                )
                """.trimIndent(),
            )
        }

        Flyway
            .configure()
            .dataSource(postgres.jdbcUrl, postgres.username, postgres.password)
            .locations("classpath:db/migration")
            .baselineVersion("78")
            .target("107")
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
                    "INSERT INTO notifications (type, to_user_id) VALUES ('$type', 1)",
                )
            }
        }

    @Test
    fun `every notification type the code can emit survives the constraint`() {
        migrate()

        val rejected = NotificationType.entries.filter { insert(it.name).isFailure }

        assertThat(rejected)
            .`as`("types the widened CHECK still rejects — their notifications would never persist")
            .isEmpty()
    }

    @Test
    fun `the two puzzle payout decisions are the ones V168 is for`() {
        migrate()

        listOf(
            NotificationType.PUZZLE_PAYOUT_CREDITED,
            NotificationType.PUZZLE_PAYOUT_REFUSED,
        ).forEach { assertThat(insert(it.name).isSuccess).`as`("%s", it).isTrue() }
    }

    @Test
    fun `the outbid notice is the one V144 is for`() {
        migrate()

        assertThat(insert(NotificationType.LOBBY_GAME_OUTBID.name).isSuccess).isTrue()
    }

    @Test
    fun `the two verification decisions are the ones V107 is for`() {
        migrate()

        listOf(
            NotificationType.KYC_APPROVED,
            NotificationType.KYC_REJECTED,
        ).forEach { assertThat(insert(it.name).isSuccess).isTrue() }
    }

    @Test
    fun `the five types the notification centre added are the ones V79 is for`() {
        migrate()

        listOf(
            NotificationType.YOUR_MOVE,
            NotificationType.TOURNAMENT_STARTING,
            NotificationType.GAME_STAKE_WON,
            NotificationType.GAME_STAKE_LOST,
            NotificationType.DEPOSIT_CREDITED,
        ).forEach { type ->
            assertThat(insert(type.name).isSuccess).`as`("%s", type).isTrue()
        }
    }

    @Test
    fun `the two responsible-gaming notices are the ones V81 is for`() {
        migrate()

        listOf(
            NotificationType.RESPONSIBLE_LIMIT_RAISED,
            NotificationType.RESPONSIBLE_BREAK_ENDED,
        ).forEach { type ->
            assertThat(insert(type.name).isSuccess).`as`("%s", type).isTrue()
        }
    }

    @Test
    fun `the appeal decision is the one V83 is for`() {
        migrate()

        assertThat(insert(NotificationType.TRIBUNAL_APPEAL_DECIDED.name).isSuccess).isTrue()
    }

    @Test
    fun `the fair-play refund is the one V87 is for`() {
        migrate()

        assertThat(insert(NotificationType.FAIRPLAY_REFUND_PAID.name).isSuccess).isTrue()
    }

    @Test
    fun `the direct message is the one V103 is for`() {
        migrate()

        assertThat(insert(NotificationType.DIRECT_MESSAGE.name).isSuccess).isTrue()
    }

    @Test
    fun `the overturned fair-play verdict is the one V139 is for`() {
        migrate()

        assertThat(insert(NotificationType.FAIRPLAY_VERDICT_OVERTURNED.name).isSuccess).isTrue()
    }

    @Test
    fun `the constraint is still a constraint`() {
        // A migration that dropped the CHECK and forgot to add it back would
        // pass both tests above.
        migrate()

        assertThat(insert("SOME_TYPE_THAT_IS_NOT_IN_THE_ENUM").isFailure).isTrue()
    }

    companion object {
        /** The newest migration that recreates `notifications_type_check`. */
        private const val LATEST_WIDENING = "V168__notifications_type_check_puzzle_payout.sql"

        private val postgres =
            PostgreSQLContainer("postgres:18-alpine")
                .withDatabaseName("notificationtypemigration")
                .withUsername("postgres")
                .withPassword("postgres")
                .apply { start() }
    }
}
