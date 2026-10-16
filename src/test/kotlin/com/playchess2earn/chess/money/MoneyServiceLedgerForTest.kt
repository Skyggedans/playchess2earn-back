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

        val entries = money.ledgerFor(legs(TOURNAMENT to "t1", SPONSORSHIP to "7"), statementTypes, 0, 50).content

        assertThat(entries.map { it.amount.toPlainString() }).containsExactlyInAnyOrder("-100.00", "-60.00")
        assertThat(entries).allSatisfy({ assertThat(it.userId).isEqualTo(funder.id) })
    }

    @Test
    fun `a type the caller did not ask for stays out, even on an asked leg`() {
        row(funder, BalanceTxType.GAME_RESERVE, "-100.00", TOURNAMENT, "t1")
        // A funder who also played and won: a win is not the brand's money.
        row(funder, BalanceTxType.TOURNAMENT_WIN, "40.00", TOURNAMENT, "t1")

        val entries = money.ledgerFor(legs(TOURNAMENT to "t1"), statementTypes, 0, 50).content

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

        val entries = money.ledgerFor(legs(SPONSORSHIP to "7"), statementTypes, 0, 50).content

        assertThat(entries.map { it.id }).containsExactly(newest.id, tiedHigh.id, tiedLow.id, oldest.id)
    }

    @Test
    fun `pages are cut in that order and say whether another one follows`() {
        val ids =
            (0 until 5).map { minutes ->
                row(funder, BalanceTxType.GAME_RESERVE, "-1.00", SPONSORSHIP, "7", at = now.minusSeconds(60L * minutes)).id
            }

        val first = money.ledgerFor(legs(SPONSORSHIP to "7"), statementTypes, 0, 2)
        val second = money.ledgerFor(legs(SPONSORSHIP to "7"), statementTypes, 1, 2)
        val last = money.ledgerFor(legs(SPONSORSHIP to "7"), statementTypes, 2, 2)

        assertThat(first.content.map { it.id }).containsExactly(ids[0], ids[1])
        assertThat(first.hasNext()).isTrue()
        assertThat(second.content.map { it.id }).containsExactly(ids[2], ids[3])
        assertThat(second.hasNext()).isTrue()
        assertThat(last.content.map { it.id }).containsExactly(ids[4])
        assertThat(last.hasNext()).isFalse()
    }

    @Test
    fun `an entry says who moved it, when, what kind, the signed amount and against what`() {
        val written = row(funder, BalanceTxType.SPONSORSHIP_SPEND, "-5.00", SPONSORSHIP, "7", at = now)

        val entry = money.ledgerFor(legs(SPONSORSHIP to "7"), statementTypes, 0, 50).content.single()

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

        val entries = money.ledgerFor(ids.map { LedgerLeg(TOURNAMENT, it, funder.id!!) }, statementTypes, 0, 500).content

        assertThat(entries.map { it.referenceId }).containsExactlyInAnyOrderElementsOf(ids)
    }

    @Test
    fun `no legs read nothing`() {
        row(funder, BalanceTxType.GAME_RESERVE, "-60.00", SPONSORSHIP, "7")

        val page = money.ledgerFor(emptyList(), statementTypes, 0, 50)

        assertThat(page.content).isEmpty()
        assertThat(page.hasNext()).isFalse()
    }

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
