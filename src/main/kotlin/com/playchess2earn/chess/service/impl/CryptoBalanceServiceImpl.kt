package com.playchess2earn.chess.service.impl

import com.playchess2earn.chess.entity.BalanceTransaction
import com.playchess2earn.chess.entity.CryptoDeposit
import com.playchess2earn.chess.entity.User
import com.playchess2earn.chess.entity.UserBalance
import com.playchess2earn.chess.enums.BalanceTxType
import com.playchess2earn.chess.enums.CryptoDepositStatus
import com.playchess2earn.chess.repository.BalanceTransactionRepository
import com.playchess2earn.chess.repository.CryptoDepositRepository
import com.playchess2earn.chess.repository.UserBalanceRepository
import com.playchess2earn.chess.service.CryptoBalanceService
import org.slf4j.LoggerFactory
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.Date

/**
 * Реализация управления балансом.
 *
 * Все операции выполняются в транзакции. `UserBalance.version` (optimistic locking)
 * защищает от race condition при параллельных кредитах одному и тому же пользователю.
 *
 * Каждое движение баланса фиксируется в журнале [BalanceTransaction] — это источник
 * правды для аудита и отчётов; `availableAmount` в `UserBalance` — это просто
 * актуальный snapshot, который всегда можно пересчитать суммой проводок.
 */
@Service
class CryptoBalanceServiceImpl(
    private val userBalanceRepository: UserBalanceRepository,
    private val balanceTransactionRepository: BalanceTransactionRepository,
    private val cryptoDepositRepository: CryptoDepositRepository,
) : CryptoBalanceService {

    private val log = LoggerFactory.getLogger(javaClass)

    @Transactional
    override fun getOrCreate(user: User, currency: String): UserBalance {
        userBalanceRepository.findByUserAndCurrency(user, currency)?.let { return it }
        return try {
            userBalanceRepository.save(UserBalance(user = user, currency = currency))
        } catch (e: DataIntegrityViolationException) {
            // Гонка с параллельным getOrCreate — фетчим существующий
            userBalanceRepository.findByUserAndCurrency(user, currency) ?: throw e
        }
    }

    @Transactional(readOnly = true)
    override fun find(user: User, currency: String): UserBalance? =
        userBalanceRepository.findByUserAndCurrency(user, currency)

    @Transactional
    override fun creditDeposit(deposit: CryptoDeposit): UserBalance {
        // Идемпотентность: депозит уже зачислен ранее → ничего не делаем
        if (deposit.status in CREDITED_OR_LATER) {
            log.debug("Deposit id={} already credited (status={}), skipping", deposit.id, deposit.status)
            return getOrCreate(deposit.user)
        }

        require(deposit.status == CryptoDepositStatus.CONFIRMED) {
            "Cannot credit deposit id=${deposit.id}: status is ${deposit.status}, must be CONFIRMED"
        }

        val balance = getOrCreate(deposit.user)
        balance.availableAmount = balance.availableAmount + deposit.amountUsd
        userBalanceRepository.save(balance)

        balanceTransactionRepository.save(
            BalanceTransaction(
                user = deposit.user,
                type = BalanceTxType.CRYPTO_DEPOSIT,
                amount = deposit.amountUsd,
                balanceAfter = balance.availableAmount,
                currency = balance.currency,
                referenceId = deposit.id,
                referenceType = "CryptoDeposit",
            )
        )

        deposit.status = CryptoDepositStatus.CREDITED
        deposit.creditedAt = Date()
        cryptoDepositRepository.save(deposit)

        log.info(
            "Credited deposit id={} user_id={} amount_usd={} new_balance={}",
            deposit.id, deposit.user.id, deposit.amountUsd, balance.availableAmount,
        )
        return balance
    }

    private companion object {
        val CREDITED_OR_LATER = setOf(
            CryptoDepositStatus.CREDITED,
            CryptoDepositStatus.SWEEPING,
            CryptoDepositStatus.SWEPT,
        )
    }
}
