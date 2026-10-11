package com.playchess2earn.chess.money

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.math.BigDecimal

/**
 * What a board leaves in the ledger (EG-528), against Postgres, through the
 * calls the lobby and the game make: the creator's reserve when the board is
 * posted, the acceptor's when it is taken, then the settlement, the void or
 * the abort that ends it.
 *
 * A free board wrote a GAME_RESERVE of 0.00 per player that moved nothing and
 * buried the real escrow in every ledger view. The cancel penalty was a
 * COMMISSION row naming no game, so nothing tied it to the round it was
 * charged for: it could not be explained, refunded or reconciled.
 */
class LedgerHygieneTest : PostgresRepositoryTest() {
    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var balances: UserBalanceRepository

    @Autowired private lateinit var transactions: BalanceTransactionRepository

    private lateinit var money: MoneyService
    private lateinit var zoe: User
    private lateinit var rook: User

    @BeforeEach
    fun setUp() {
        transactions.deleteAll()

        zoe = users.save(User(email = "eg528-zoe@example.com", nickname = "eg528zoe", roles = listOf(UserRole.USER)))
        rook = users.save(User(email = "eg528-rook@example.com", nickname = "eg528rook", roles = listOf(UserRole.USER)))
        listOf(zoe, rook).forEach { balances.save(UserBalance(user = it, availableAmount = BigDecimal("50.00"))) }

        money = MoneyService(balances, transactions, MoneyProperties(enforce = true))
    }

    @Test
    fun `a free board leaves nothing in the ledger, from its posting to its void`() {
        money.reserve(zoe, FREE, BigDecimal.ZERO)
        money.reserve(rook, FREE, BigDecimal("0.00"))

        assertThat(money.holdsEscrow(FREE)).isFalse()
        assertThat(money.cancelReserve(FREE)).isFalse()

        assertThat(rowsOf(FREE)).isEmpty()
        assertThat(listOf(zoe, rook).map { available(it) }).allSatisfy { assertThat(it).isEqualByComparingTo("50.00") }
    }

    @Test
    fun `a staked board escrows and settles as it always has`() {
        money.reserve(zoe, STAKED, BigDecimal("10.00"))
        money.reserve(rook, STAKED, BigDecimal("10.00"))

        val summary = money.settle(STAKED, BigDecimal("10.00"), zoe.id!!, rook.id!!, winnerUserId = zoe.id)

        assertThat(summary.settled).isTrue()
        assertThat(rowsOf(STAKED).map { it.type.name to it.amount.toPlainString() }).containsExactlyInAnyOrder(
            "GAME_RESERVE" to "-10.00",
            "GAME_RESERVE" to "-10.00",
            "GAME_RESERVE_RELEASE" to "10.00",
            "GAME_RESERVE_RELEASE" to "10.00",
            "GAME_LOSS" to "-10.00",
            "GAME_WIN" to "9.50",
        )
        assertThat(available(zoe)).isEqualByComparingTo("59.50")
        assertThat(available(rook)).isEqualByComparingTo("40.00")
    }

    @Test
    fun `the cancel penalty is a movement of its own, charged against the game it was charged for`() {
        money.reserve(zoe, STAKED, BigDecimal("10.00"))
        money.reserve(rook, STAKED, BigDecimal("10.00"))

        // The void: both stakes back, then the no-show pays.
        assertThat(money.cancelReserve(STAKED)).isTrue()
        money.chargeCancelPenalty(rook, STAKED)

        val penalty = rowsOf(STAKED).single { it.user.id == rook.id && it.amount.signum() < 0 && it.type != BalanceTxType.GAME_RESERVE }

        assertThat(penalty.type.name).isEqualTo("CANCEL_PENALTY")
        assertThat(penalty.amount).isEqualByComparingTo("-1.00")
        assertThat(penalty.balanceAfter).isEqualByComparingTo("49.00")
        assertThat(available(rook)).isEqualByComparingTo("49.00")
        assertThat(available(zoe)).isEqualByComparingTo("50.00")
        assertThat(transactions.findAll().filter { it.referenceId == null }).isEmpty()
        // Not escrow: the board holds nothing after it.
        assertThat(money.holdsEscrow(STAKED)).isFalse()
    }

    private fun rowsOf(gameId: String): List<BalanceTransaction> =
        transactions.findAllByReferenceTypeAndReferenceId(MoneyService.REF_LOBBY_GAME, gameId)

    private fun available(user: User): BigDecimal = balances.findByUserIdAndCurrency(user.id!!, "USD")!!.availableAmount

    private companion object {
        const val FREE = "eg528fr"
        const val STAKED = "eg528st"
    }
}
