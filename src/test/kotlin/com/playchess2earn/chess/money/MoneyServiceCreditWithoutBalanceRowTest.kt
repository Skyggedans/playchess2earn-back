package com.playchess2earn.chess.money

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import java.math.BigDecimal

/**
 * A credit to somebody who has never had a balance (EG-616), against Postgres,
 * through the calls the sponsor and tournament modules make.
 *
 * A balance row is opened by a deposit or a stake. A player who has done
 * neither has none, and every credit that reached them out of somebody else's
 * money found no row and stopped there: the payer's side was already written,
 * so a fresh player's first mission reward or first tournament prize left the
 * payer's balance and arrived nowhere. On the stand, a ◎2 mission claim read
 * PAID, the brand was charged −2.00, and the player stayed at 0.00 with no
 * MISSION_REWARD line.
 *
 * A debit from somebody without a row is a different matter: there is nothing
 * to take, so nothing is taken, as before — but it is logged, not silent.
 */
class MoneyServiceCreditWithoutBalanceRowTest : PostgresRepositoryTest() {
    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var balances: UserBalanceRepository

    @Autowired private lateinit var transactions: BalanceTransactionRepository

    private val appender = ListAppender<ILoggingEvent>()
    private val logger = LoggerFactory.getLogger(MoneyService::class.java) as Logger

    private lateinit var money: MoneyService
    private lateinit var brand: User
    private lateinit var newcomer: User

    @BeforeEach
    fun setUp() {
        appender.start()
        logger.addAppender(appender)

        transactions.deleteAll()

        money = MoneyService(balances, transactions, MoneyProperties(enforce = true))

        brand = player("brand")
        balances.save(UserBalance(user = brand, availableAmount = BigDecimal("500.00")))
        // The mission budget, held under the campaign as a launch holds it.
        money.reserve(brand, MoneyService.REF_SPONSORSHIP, CAMPAIGN, BigDecimal("400.00"))

        // Never deposited, never staked: no balance row at all.
        newcomer = player("new")
    }

    @AfterEach
    fun releaseLog() {
        logger.detachAppender(appender)
    }

    @Test
    fun `a mission reward to a player without a balance opens one, credits it and writes the MISSION_REWARD line`() {
        assertThat(balances.findByUserIdAndCurrency(newcomer.id!!, USD)).isNull()

        val before = custodyOf(brand, newcomer)

        assertThat(payMissionReward(BigDecimal("2.00"))).isTrue()

        val opened = balances.findByUserIdAndCurrency(newcomer.id!!, USD)

        assertThat(opened).describedAs("the newcomer's balance row").isNotNull()
        assertThat(opened!!.availableAmount).isEqualByComparingTo("2.00")
        assertThat(opened.pendingAmount).isEqualByComparingTo("0.00")

        val line = transactions.findAllByUserIdOrderByCreatedAtDesc(newcomer.id!!).single()

        assertThat(line.type).isEqualTo(BalanceTxType.MISSION_REWARD)
        assertThat(line.amount).isEqualByComparingTo("2.00")
        assertThat(line.balanceAfter).isEqualByComparingTo("2.00")
        assertThat(line.referenceType to line.referenceId).isEqualTo(MoneyService.REF_SPONSORSHIP to CAMPAIGN)

        // What left the brand is what reached the player: the spend and the
        // reward cancel out, and the two of them hold what they held before.
        val spend = transactions.findAllByUserIdOrderByCreatedAtDesc(brand.id!!).single { it.type == BalanceTxType.SPONSORSHIP_SPEND }

        assertThat(spend.amount.add(line.amount)).isEqualByComparingTo("0.00")
        assertThat(custodyOf(brand, newcomer)).isEqualByComparingTo(before)
        assertThat(custodyOf(brand)).isEqualByComparingTo("498.00")
    }

    @Test
    fun `a tournament prize to a winner without a balance opens one, credits it and writes the TOURNAMENT_WIN line`() {
        // A free-entry event: the organizer's fund and the brand's boost are
        // the whole pot, and the winner never staked anything, so a prize is
        // the first money that ever reaches them.
        val organizer = player("org")

        balances.save(UserBalance(user = organizer, availableAmount = BigDecimal("50.00")))
        money.reserve(organizer, MoneyService.REF_TOURNAMENT, TOURNAMENT, BigDecimal("10.00"))
        money.reserve(brand, MoneyService.REF_TOURNAMENT, TOURNAMENT, BigDecimal("5.00"))

        val before = custodyOf(organizer, brand, newcomer)

        money.settlePot(
            referenceType = MoneyService.REF_TOURNAMENT,
            referenceId = TOURNAMENT,
            entries = mapOf(organizer.id!! to BigDecimal("10.00"), brand.id!! to BigDecimal("5.00")),
            payouts = mapOf(newcomer.id!! to BigDecimal("15.00")),
            winType = BalanceTxType.TOURNAMENT_WIN,
            lossType = BalanceTxType.TOURNAMENT_LOSS,
            types = mapOf(brand.id!! to BalanceTxType.SPONSORSHIP_SPEND),
        )

        assertThat(balances.findByUserIdAndCurrency(newcomer.id!!, USD)?.availableAmount)
            .describedAs("the winner's available balance")
            .isEqualByComparingTo("15.00")

        val line = transactions.findAllByUserIdOrderByCreatedAtDesc(newcomer.id!!).single()

        assertThat(line.type).isEqualTo(BalanceTxType.TOURNAMENT_WIN)
        assertThat(line.amount).isEqualByComparingTo("15.00")
        assertThat(line.balanceAfter).isEqualByComparingTo("15.00")
        assertThat(line.referenceType to line.referenceId).isEqualTo(MoneyService.REF_TOURNAMENT to TOURNAMENT)

        assertThat(custodyOf(organizer, brand, newcomer)).isEqualByComparingTo(before)
        assertThat(custodyOf(organizer)).isEqualByComparingTo("40.00")
    }

    @Test
    fun `a recipient who already has a balance is credited on that row exactly as before`() {
        balances.save(UserBalance(user = newcomer, availableAmount = BigDecimal("7.00")))

        assertThat(payMissionReward(BigDecimal("2.00"))).isTrue()

        assertThat(balances.findAll().filter { it.user.id == newcomer.id }).hasSize(1)
        assertThat(balances.findByUserIdAndCurrency(newcomer.id!!, USD)!!.availableAmount).isEqualByComparingTo("9.00")

        val line = transactions.findAllByUserIdOrderByCreatedAtDesc(newcomer.id!!).single()

        assertThat(line.type).isEqualTo(BalanceTxType.MISSION_REWARD)
        assertThat(line.amount).isEqualByComparingTo("2.00")
        assertThat(line.balanceAfter).isEqualByComparingTo("9.00")
    }

    @Test
    fun `a debit from somebody without a balance takes nothing, as before, and says so in the log`() {
        // An entry booked while enforcement was off never reserved anything,
        // so its player may have no row when the pot settles under
        // enforcement. There is nothing to take; the shortfall must at least
        // be visible to whoever reconciles the pot.
        val payer = player("payer")

        balances.save(UserBalance(user = payer, availableAmount = BigDecimal("20.00")))
        money.reserve(payer, MoneyService.REF_TOURNAMENT, TOURNAMENT, BigDecimal("3.00"))

        money.settlePot(
            referenceType = MoneyService.REF_TOURNAMENT,
            referenceId = TOURNAMENT,
            entries = mapOf(payer.id!! to BigDecimal("3.00"), newcomer.id!! to BigDecimal("3.00")),
            payouts = mapOf(payer.id!! to BigDecimal("6.00")),
            winType = BalanceTxType.TOURNAMENT_WIN,
            lossType = BalanceTxType.TOURNAMENT_LOSS,
        )

        assertThat(balances.findByUserIdAndCurrency(newcomer.id!!, USD)).describedAs("a row opened for a debit").isNull()
        assertThat(transactions.findAllByUserIdOrderByCreatedAtDesc(newcomer.id!!)).isEmpty()

        val warning = appender.list.singleOrNull { it.level == Level.WARN }

        assertThat(warning).describedAs("a WARN about the debit that found no balance").isNotNull()
        assertThat(warning!!.formattedMessage)
            .contains(newcomer.id.toString(), "TOURNAMENT_LOSS", "-3.00", MoneyService.REF_TOURNAMENT, TOURNAMENT)
    }

    private fun payMissionReward(amount: BigDecimal): Boolean =
        money.payFromReserve(
            holderUserId = brand.id!!,
            referenceType = MoneyService.REF_SPONSORSHIP,
            referenceId = CAMPAIGN,
            toUser = newcomer,
            amount = amount,
            debitType = BalanceTxType.SPONSORSHIP_SPEND,
            creditType = BalanceTxType.MISSION_REWARD,
        )

    /** Available plus pending across [holders]: what they hold between them. */
    private fun custodyOf(vararg holders: User): BigDecimal =
        holders.fold(BigDecimal.ZERO) { sum, holder ->
            val row = balances.findByUserIdAndCurrency(holder.id!!, USD)

            sum.add(row?.availableAmount ?: BigDecimal.ZERO).add(row?.pendingAmount ?: BigDecimal.ZERO)
        }

    private fun player(name: String): User =
        users.save(User(email = "eg616-$name@example.com", nickname = "eg616$name", roles = listOf(UserRole.USER)))

    private companion object {
        const val USD = "USD"
        const val CAMPAIGN = "eg616-campaign"
        const val TOURNAMENT = "eg616-tournament"
    }
}
