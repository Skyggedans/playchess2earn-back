package com.playchess2earn.chess.crypto

import org.springframework.data.jpa.repository.JpaRepository

interface CryptoAutoWithdrawalRepository : JpaRepository<CryptoAutoWithdrawal, Long> {
    fun findByUserId(userId: Long): CryptoAutoWithdrawal?

    fun findAllByEnabledTrue(): List<CryptoAutoWithdrawal>
}
