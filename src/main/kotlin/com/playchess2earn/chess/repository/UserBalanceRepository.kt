package com.playchess2earn.chess.repository

import com.playchess2earn.chess.entity.User
import com.playchess2earn.chess.entity.UserBalance
import org.springframework.data.repository.CrudRepository

/**
 * Репозиторий внутренних балансов [UserBalance].
 *
 * Главный лукап — [findByUserAndCurrency]: используется всеми сервисами,
 * работающими с балансом (CryptoBalanceService, MoneyService, будущий FiatBalanceService).
 */
interface UserBalanceRepository : CrudRepository<UserBalance, Long> {
    fun findByUserAndCurrency(user: User, currency: String): UserBalance?
    fun findAllByUser(user: User): List<UserBalance>
}
