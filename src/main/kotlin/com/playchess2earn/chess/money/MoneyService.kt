package com.playchess2earn.chess.money

import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.user.User
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import java.math.BigDecimal


/**
 * The game's balance façade — `game` and `lobby` call it to check funds, reserve
 * bets, refund and take cancel penalties. It is now backed by the [UserBalance] /
 * [BalanceTransaction] ledger instead of the old stub.
 *
 * Every method is a no-op / permissive unless [MoneyProperties.enforce] is on, so
 * this can ship before deposits exist without breaking paid games (see
 * [MoneyProperties]). Balance mutations run inside the caller's `@Transactional`
 * boundary and contend the `@Version` row, so a concurrent conflict rolls the
 * caller's transaction back (retry is a follow-up once enforcement is enabled).
 *
 * Reserves are additive per lobby id and can span both players (creator's bet,
 * acceptor's bet, a priority commission all reference the same lobby id), so
 * [cancelReserve] releases every still-held reserve under that id across users.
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

        balanceTransactionRepository
            .findAllByReferenceTypeAndReferenceId(REF_LOBBY_GAME, lobbyGameId)
            .filter { it.type == BalanceTxType.GAME_RESERVE || it.type == BalanceTxType.GAME_RESERVE_RELEASE }
            .groupBy { it.user.id!! }
            .forEach { (userId, rows) ->
                // GAME_RESERVE amounts are negative (−bet), releases positive; the
                // sum of −amount is what is still held for this lobby.
                val held = rows.fold(BigDecimal.ZERO) { acc, row -> acc.subtract(row.amount) }

                if (held > BigDecimal.ZERO) {
                    releaseReserve(userId, lobbyGameId, held)
                }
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
