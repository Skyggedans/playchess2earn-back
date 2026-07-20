package com.playchess2earn.chess.money

import org.springframework.data.jpa.repository.JpaRepository


interface BalanceTransactionRepository : JpaRepository<BalanceTransaction, Long> {
    fun findAllByUserIdOrderByCreatedAtDesc(userId: Long): List<BalanceTransaction>

    fun findAllByReferenceTypeAndReferenceId(
        referenceType: String,
        referenceId: String,
    ): List<BalanceTransaction>
}
