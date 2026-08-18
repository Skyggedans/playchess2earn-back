package com.playchess2earn.chess.crypto

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query

interface CryptoAutoWithdrawalRepository : JpaRepository<CryptoAutoWithdrawal, Long> {
    fun findByUserId(userId: Long): CryptoAutoWithdrawal?

    fun findAllByEnabledTrue(): List<CryptoAutoWithdrawal>

    /** Ids only: the batch must not carry detached entities across transactions. */
    @Query("select a.id from CryptoAutoWithdrawal a where a.enabled = true")
    fun findAllEnabledIds(): List<Long>
}
