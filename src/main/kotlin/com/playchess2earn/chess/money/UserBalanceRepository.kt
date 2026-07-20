package com.playchess2earn.chess.money

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import java.math.BigDecimal

interface UserBalanceRepository : JpaRepository<UserBalance, Long> {
    fun findByUserIdAndCurrency(
        userId: Long,
        currency: String,
    ): UserBalance?

    /** Total custody: available + pending across all USD balances (for reconciliation). */
    @Query("select coalesce(sum(b.availableAmount + b.pendingAmount), 0) from UserBalance b where b.currency = 'USD'")
    fun totalCustodyUsd(): BigDecimal
}
