package com.playchess2earn.chess.money

import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.user.User
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.math.RoundingMode


/**
 * The game's balance façade — `game` and `lobby` call it to check funds, reserve
 * bets, refund, take cancel penalties and settle a finished game. It is backed by
 * the [UserBalance] / [BalanceTransaction] ledger.
 *
 * Every method is a no-op / permissive unless [MoneyProperties.enforce] is on, so
 * this can ship before deposits exist without breaking paid games (see
 * [MoneyProperties]). Balance mutations run inside the caller's `@Transactional`
 * boundary and contend the `@Version` row, so a concurrent conflict rolls the
 * caller's transaction back (retry is a follow-up once enforcement is enabled).
 *
 * Money model: [UserBalance.availableAmount] is spendable, [UserBalance.pendingAmount]
 * is escrowed (an open bet reserve). A reserve moves available → pending; on
 * settlement every escrow is first released back to available, then the wager is
 * charged, so every ledger row carries a real signed delta to available (no
 * zero-amount rows). Reserves are additive per lobby id and span both players, so
 * releases key on the lobby id across users.
 */
@Service
class MoneyService(
    private val userBalanceRepository: UserBalanceRepository,
    private val balanceTransactionRepository: BalanceTransactionRepository,
    private val moneyProperties: MoneyProperties,
) {
    fun hasMoneyOnBalance(user: User, amount: BigDecimal): Boolean {
        if (!moneyProperties.enforce) return true

        val balance = userBalanceRepository.findByUserIdAndCurrency(user.id!!, CURRENCY_USD)

        return balance != null && balance.availableAmount >= amount
    }

    fun reserve(user: User, lobbyGameId: String, amount: BigDecimal) {
        if (!moneyProperties.enforce) return

        val balance = getOrCreate(user)

        if (balance.availableAmount < amount) {
            throw ApiException(HttpStatus.BAD_REQUEST, "Not enough money")
        }

        val updated = userBalanceRepository.saveAndFlush(
            balance.copy(
                availableAmount = balance.availableAmount.subtract(amount),
                pendingAmount = balance.pendingAmount.add(amount),
            )
        )

        record(user, BalanceTxType.GAME_RESERVE, amount.negate(), updated.availableAmount, REF_LOBBY_GAME, lobbyGameId)
    }

    fun cancelReserve(lobbyGameId: String) {
        if (!moneyProperties.enforce) return

        heldByUser(lobbyGameId).forEach { (userId, held) ->
            if (held > BigDecimal.ZERO) releaseReserve(userId, lobbyGameId, held)
        }
    }

    fun takeCommission(user: User) {
        if (!moneyProperties.enforce) return

        val balance = getOrCreate(user)
        val charge = balance.availableAmount.min(moneyProperties.cancelPenalty)

        if (charge <= BigDecimal.ZERO) return

        val updated = userBalanceRepository.saveAndFlush(
            balance.copy(availableAmount = balance.availableAmount.subtract(charge))
        )

        record(user, BalanceTxType.COMMISSION, charge.negate(), updated.availableAmount, null, null)
    }

    /**
     * Settles a finished, staked game. Idempotent: if the lobby's escrow is
     * already released (a re-run), it does nothing.
     *
     * Every player's escrow is first returned to available; then any priority
     * commission (escrow beyond the stake) is taken as a house fee; then the
     * wager is applied — on a decisive result the loser's stake goes to the
     * winner minus [MoneyProperties.settlementRake], on a draw both stakes simply
     * stay refunded. [winnerUserId] is null for a draw.
     */
    @Transactional
    fun settle(
        lobbyGameId: String,
        stake: BigDecimal,
        whiteUserId: Long,
        blackUserId: Long,
        winnerUserId: Long?,
    ) {
        if (!moneyProperties.enforce) return

        val held = heldByUser(lobbyGameId)

        if (held.values.none { it > BigDecimal.ZERO }) return

        held.forEach { (userId, amount) ->
            if (amount > BigDecimal.ZERO) releaseReserve(userId, lobbyGameId, amount)
        }

        listOf(whiteUserId, blackUserId).forEach { userId ->
            val commission = (held[userId] ?: BigDecimal.ZERO).subtract(stake)

            if (commission > BigDecimal.ZERO) {
                applyToAvailable(userId, commission.negate(), BalanceTxType.COMMISSION, lobbyGameId)
            }
        }

        if (winnerUserId != null) {
            val loserUserId = if (winnerUserId == whiteUserId) blackUserId else whiteUserId
            val rake = stake.multiply(moneyProperties.settlementRake).setScale(2, RoundingMode.HALF_UP)

            applyToAvailable(loserUserId, stake.negate(), BalanceTxType.GAME_LOSS, lobbyGameId)
            applyToAvailable(winnerUserId, stake.subtract(rake), BalanceTxType.GAME_WIN, lobbyGameId)
        }
    }

    /**
     * Credits an external inflow (a confirmed crypto deposit) to a user's
     * available balance and records it. Deliberately NOT gated by
     * [MoneyProperties.enforce]: deposits must fund balances so game enforcement
     * can be switched on later. Idempotency is the caller's responsibility (the
     * deposit's own lifecycle status), so this just adds and records once.
     */
    @Transactional
    fun credit(
        user: User,
        amount: BigDecimal,
        type: BalanceTxType,
        referenceType: String?,
        referenceId: String?,
    ) {
        val balance = getOrCreate(user)
        val updated = userBalanceRepository.saveAndFlush(
            balance.copy(availableAmount = balance.availableAmount.add(amount))
        )

        record(user, type, amount, updated.availableAmount, referenceType, referenceId)
    }

    /**
     * Amount still escrowed under [lobbyGameId] per user: the sum of −amount over
     * this lobby's reserve and release rows (reserves are negative, releases
     * positive), so a fully-released or over-released lobby is ≤ 0.
     */
    private fun heldByUser(lobbyGameId: String): Map<Long, BigDecimal> =
        balanceTransactionRepository
            .findAllByReferenceTypeAndReferenceId(REF_LOBBY_GAME, lobbyGameId)
            .filter { it.type == BalanceTxType.GAME_RESERVE || it.type == BalanceTxType.GAME_RESERVE_RELEASE }
            .groupBy { it.user.id!! }
            .mapValues { (_, rows) -> rows.fold(BigDecimal.ZERO) { acc, row -> acc.subtract(row.amount) } }

    private fun releaseReserve(userId: Long, lobbyGameId: String, amount: BigDecimal) {
        val balance = userBalanceRepository.findByUserIdAndCurrency(userId, CURRENCY_USD) ?: return

        val updated = userBalanceRepository.saveAndFlush(
            balance.copy(
                availableAmount = balance.availableAmount.add(amount),
                pendingAmount = balance.pendingAmount.subtract(amount),
            )
        )

        record(balance.user, BalanceTxType.GAME_RESERVE_RELEASE, amount, updated.availableAmount, REF_LOBBY_GAME, lobbyGameId)
    }

    private fun applyToAvailable(userId: Long, delta: BigDecimal, type: BalanceTxType, lobbyGameId: String) {
        val balance = userBalanceRepository.findByUserIdAndCurrency(userId, CURRENCY_USD) ?: return

        val updated = userBalanceRepository.saveAndFlush(
            balance.copy(availableAmount = balance.availableAmount.add(delta))
        )

        record(balance.user, type, delta, updated.availableAmount, REF_LOBBY_GAME, lobbyGameId)
    }

    private fun getOrCreate(user: User): UserBalance {
        userBalanceRepository.findByUserIdAndCurrency(user.id!!, CURRENCY_USD)?.let { return it }

        return try {
            userBalanceRepository.saveAndFlush(UserBalance(user = user))
        } catch (_: DataIntegrityViolationException) {
            userBalanceRepository.findByUserIdAndCurrency(user.id!!, CURRENCY_USD)!!
        }
    }

    private fun record(
        user: User,
        type: BalanceTxType,
        amount: BigDecimal,
        balanceAfter: BigDecimal,
        referenceType: String?,
        referenceId: String?,
    ) {
        balanceTransactionRepository.save(
            BalanceTransaction(
                user = user,
                type = type,
                amount = amount,
                balanceAfter = balanceAfter,
                referenceType = referenceType,
                referenceId = referenceId,
            )
        )
    }

    companion object {
        private const val CURRENCY_USD = "USD"
        private const val REF_LOBBY_GAME = "LobbyGame"
    }
}
