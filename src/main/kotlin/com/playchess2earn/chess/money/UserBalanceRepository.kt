package com.playchess2earn.chess.money

import org.springframework.data.jpa.repository.JpaRepository


interface UserBalanceRepository : JpaRepository<UserBalance, Long> {
    fun findByUserIdAndCurrency(userId: Long, currency: String): UserBalance?
}
