package com.playchess2earn.chess.money

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.JdbcTemplate
import java.math.BigDecimal
import java.sql.Timestamp
import java.time.Instant
import java.time.temporal.ChronoUnit
import javax.sql.DataSource

/**
 * A brand's statement read off the ledger by exact legs (EG-610), against
 * Postgres.
 *
 * Reserve and release types are shared by everybody under one reference — a
 * tournament holds the organizer's fund, each entry and the brand's boost under
 * the same id — so a leg is (reference type, reference id, user) and nothing
 * less. A match on the reference alone would put the organizer's money on the
 * brand's statement; a match on the id alone would mix a campaign with a lobby
 * game that happens to share its number.
 */
class MoneyServiceLedgerForTest : PostgresRepositoryTest() {
    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var balances: UserBalanceRepository

    @Autowired private lateinit var transactions: BalanceTransactionRepository

    @Autowired private lateinit var dataSource: DataSource

    private lateinit var money: MoneyService
    private lateinit var jdbc: JdbcTemplate
    private lateinit var funder: User
    private lateinit var organizer: User

    private val now: Instant = Instant.now().truncatedTo(ChronoUnit.MILLIS)

    private val statementTypes =
        setOf(
            BalanceTxType.GAME_RESERVE,
            BalanceTxType.GAME_RESERVE_RELEASE,
            BalanceTxType.SPONSORSHIP_SPEND,
            BalanceTxType.SPONSORSHIP_FEE,
            BalanceTxType.TOURNAMENT_LOSS,
        )

    @BeforeEach
    fun setUp() {
        transactions.deleteAll()

        jdbc = JdbcTemplate(dataSource)
        funder = users.save(User(email = "eg610-funder@example.com", nickname = "eg610funder", roles = listOf(UserRole.USER)))
        organizer = users.save(User(email = "eg610-org@example.com", nickname = "eg610org", roles = listOf(UserRole.USER)))
        money = MoneyService(balances, transactions, MoneyProperties(enforce = true))
    }

    @Test
    fun `only the asked legs come back, never another holder of the same reference or the same id under another type`() {
        row(funder, BalanceTxType.GAME_RESERVE, "-100.00", TOURNAMENT, "t1")
        row(funder, BalanceTxType.GAME_RESERVE, "-60.00", SPONSORSHIP, "7")
        // The organizer's own fund, escrowed under the brand's event.
        row(organizer, BalanceTxType.GAME_RESERVE, "-50.00", TOURNAMENT, "t1")
        // Another of the funder's events, not asked for.
        row(funder, BalanceTxType.GAME_RESERVE, "-30.00", TOURNAMENT, "t2")
        // The campaign's number, under a lobby game's reference type.
        row(funder, BalanceTxType.GAME_RESERVE, "-1.00", "LobbyGame", "7")

        val entries = money.ledgerFor(legs(TOURNAMENT to "t1", SPONSORSHIP to "7"), statementTypes, null, 50).entries

        assertThat(entries.map { it.amount.toPlainString() }).containsExactlyInAnyOrder("-100.00", "-60.00")
        assertThat(entries).allSatisfy({ assertThat(it.userId).isEqualTo(funder.id) })
    }

    @Test
    fun `a type the caller did not ask for stays out, even on an asked leg`() {
        row(funder, BalanceTxType.GAME_RESERVE, "-100.00", TOURNAMENT, "t1")
        // A funder who also played and won: a win is not the brand's money.
        row(funder, BalanceTxType.TOURNAMENT_WIN, "40.00", TOURNAMENT, "t1")

        val entries = money.ledgerFor(legs(TOURNAMENT to "t1"), statementTypes, null, 50).entries

        assertThat(entries.map { it.type }).containsExactly(BalanceTxType.GAME_RESERVE)
    }

    @Test
    fun `rows come newest first by time, the id only breaking a tie, though the newer row holds the lower id`() {
        // Written newest first, so ids run against time: an order by id would
        // read this statement upside down (EG-513).
        val newest = row(funder, BalanceTxType.SPONSORSHIP_FEE, "-1.50", SPONSORSHIP, "7", at = now)
        val tiedLow = row(funder, BalanceTxType.GAME_RESERVE_RELEASE, "55.00", SPONSORSHIP, "7", at = now.minusSeconds(60))
        val tiedHigh = row(funder, BalanceTxType.SPONSORSHIP_SPEND, "-5.00", SPONSORSHIP, "7", at = now.minusSeconds(60))
        val oldest = row(funder, BalanceTxType.GAME_RESERVE, "-60.00", SPONSORSHIP, "7", at = now.minusSeconds(3_600))

        val entries = money.ledgerFor(legs(SPONSORSHIP to "7"), statementTypes, null, 50).entries

        assertThat(entries.map { it.id }).containsExactly(newest.id, tiedHigh.id, tiedLow.id, oldest.id)
    }

    @Test
    fun `pages are cut in that order and say whether another one follows`() {
        val ids =
            (0 until 5).map { minutes ->
                row(funder, BalanceTxType.GAME_RESERVE, "-1.00", SPONSORSHIP, "7", at = now.minusSeconds(60L * minutes)).id
            }

        val first = money.ledgerFor(legs(SPONSORSHIP to "7"), statementTypes, null, 2)
        val second = money.ledgerFor(legs(SPONSORSHIP to "7"), statementTypes, cursorOf(first), 2)
        val last = money.ledgerFor(legs(SPONSORSHIP to "7"), statementTypes, cursorOf(second), 2)

        assertThat(first.entries.map { it.id }).containsExactly(ids[0], ids[1])
        assertThat(first.hasMore).isTrue()
        assertThat(second.entries.map { it.id }).containsExactly(ids[2], ids[3])
        assertThat(second.hasMore).isTrue()
        assertThat(last.entries.map { it.id }).containsExactly(ids[4])
        assertThat(last.hasMore).isFalse()
    }

    @Test
    fun `a movement written above the window while somebody reads does not serve a seen row again`() {
        val ids =
            (0 until 4).map { minutes ->
                row(funder, BalanceTxType.GAME_RESERVE, "-1.00", SPONSORSHIP, "7", at = now.minusSeconds(60L * (minutes + 1))).id
            }

        val first = money.ledgerFor(legs(SPONSORSHIP to "7"), statementTypes, null, 2)

        assertThat(first.entries.map { it.id }).containsExactly(ids[0], ids[1])

        // The brand spends again while the reader is still on page one. Counted
        // from the top, the next two rows would start one short of where the
        // reader got to and repeat the row they are looking at.
        row(funder, BalanceTxType.SPONSORSHIP_SPEND, "-9.00", SPONSORSHIP, "7", at = now)

        val second = money.ledgerFor(legs(SPONSORSHIP to "7"), statementTypes, cursorOf(first), 2)

        assertThat(second.entries.map { it.id }).containsExactly(ids[2], ids[3])
    }

    @Test
    fun `a cursor on an instant two rows share steps past exactly the one it names`() {
        val low = row(funder, BalanceTxType.GAME_RESERVE, "-1.00", SPONSORSHIP, "7", at = now)
        val high = row(funder, BalanceTxType.GAME_RESERVE, "-2.00", SPONSORSHIP, "7", at = now)

        val first = money.ledgerFor(legs(SPONSORSHIP to "7"), statementTypes, null, 1)

        assertThat(first.entries.single().id).isEqualTo(high.id)

        val second = money.ledgerFor(legs(SPONSORSHIP to "7"), statementTypes, cursorOf(first), 1)

        assertThat(second.entries.single().id).isEqualTo(low.id)
        assertThat(second.hasMore).isFalse()
    }

    @Test
    fun `an entry says who moved it, when, what kind, the signed amount and against what`() {
        val written = row(funder, BalanceTxType.SPONSORSHIP_SPEND, "-5.00", SPONSORSHIP, "7", at = now)

        val entry = money.ledgerFor(legs(SPONSORSHIP to "7"), statementTypes, null, 50).entries.single()

        assertThat(entry.id).isEqualTo(written.id)
        assertThat(entry.at).isEqualTo(now)
        assertThat(entry.userId).isEqualTo(funder.id)
        assertThat(entry.nickname).isEqualTo("eg610funder")
        assertThat(entry.type).isEqualTo(BalanceTxType.SPONSORSHIP_SPEND)
        assertThat(entry.amount).isEqualByComparingTo("-5.00")
        assertThat(entry.referenceType).isEqualTo(SPONSORSHIP)
        assertThat(entry.referenceId).isEqualTo("7")
    }

    @Test
    fun `hundreds of legs are answered whole`() {
        // A brand with a long history: a campaign hold and an event boost per
        // leg, every one of them on the statement.
        val ids = (1..300).map { "t$it" }

        ids.forEach { row(funder, BalanceTxType.GAME_RESERVE, "-1.00", TOURNAMENT, it) }

        val entries = money.ledgerFor(ids.map { LedgerLeg(TOURNAMENT, it, funder.id!!) }, statementTypes, null, 500).entries

        assertThat(entries.map { it.referenceId }).containsExactlyInAnyOrderElementsOf(ids)
    }

    @Test
    fun `no legs read nothing`() {
        row(funder, BalanceTxType.GAME_RESERVE, "-60.00", SPONSORSHIP, "7")

        val page = money.ledgerFor(emptyList(), statementTypes, null, 50)

        assertThat(page.entries).isEmpty()
        assertThat(page.hasMore).isFalse()
    }

    /** Where the next page resumes: the last row of the one just read. */
    private fun cursorOf(page: LedgerPage): LedgerCursor = page.entries.last().let { LedgerCursor(it.at, it.id) }

    private fun legs(vararg references: Pair<String, String>): List<LedgerLeg> =
        references.map { (type, id) -> LedgerLeg(type, id, funder.id!!) }

    private fun row(
        user: User,
        type: BalanceTxType,
        amount: String,
        referenceType: String,
        referenceId: String,
        at: Instant? = null,
    ): BalanceTransaction {
        val saved =
            transactions.saveAndFlush(
                BalanceTransaction(
                    user = user,
                    type = type,
                    amount = BigDecimal(amount),
                    balanceAfter = BigDecimal.ZERO,
                    referenceType = referenceType,
                    referenceId = referenceId,
                ),
            )

        at?.let { jdbc.update("update balance_transactions set created_at = ? where id = ?", Timestamp.from(it), saved.id) }

        return saved
    }

    private companion object {
        const val SPONSORSHIP = MoneyService.REF_SPONSORSHIP
        const val TOURNAMENT = MoneyService.REF_TOURNAMENT
    }
}
