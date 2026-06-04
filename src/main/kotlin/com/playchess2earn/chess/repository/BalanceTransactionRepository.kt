package com.playchess2earn.chess.repository

import com.playchess2earn.chess.entity.BalanceTransaction
import com.playchess2earn.chess.entity.User
import org.springframework.data.repository.CrudRepository

/**
 * Репозиторий журнала движений баланса [BalanceTransaction].
 *
 * История по пользователю — для UI/отчётности; единый источник правды о том,
 * как сложился текущий баланс из последовательности операций.
 */
interface BalanceTransactionRepository : CrudRepository<BalanceTransaction, Long> {
    fun findAllByUserOrderByCreatedAtDesc(user: User): List<BalanceTransaction>
}
