package com.playchess2earn.chess.crypto

import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import java.util.Date

interface CryptoDepositIntentRepository : JpaRepository<CryptoDepositIntent, Long> {
    /**
     * The one intent a newly-detected transfer may attach to. At most one can
     * exist, held by the partial unique index on (user, network, token) where
     * the status is OPEN, so this never has to break a tie.
     */
    fun findFirstByUserIdAndNetworkAndTokenAndStatusAndExpiresAtAfter(
        userId: Long,
        network: CryptoNetwork,
        token: CryptoToken,
        status: CryptoDepositIntentStatus,
        expiresAt: Date,
    ): CryptoDepositIntent?

    /**
     * For superseding on create. No expiry filter: an open row here may well
     * have lapsed already, and that is exactly the one being replaced.
     */
    fun findAllByUserIdAndNetworkAndTokenAndStatus(
        userId: Long,
        network: CryptoNetwork,
        token: CryptoToken,
        status: CryptoDepositIntentStatus,
    ): List<CryptoDepositIntent>

    fun findAllByUserIdAndStatusOrderByCreatedAtDesc(
        userId: Long,
        status: CryptoDepositIntentStatus,
        pageable: Pageable,
    ): List<CryptoDepositIntent>

    fun findAllByUserIdOrderByCreatedAtDesc(
        userId: Long,
        pageable: Pageable,
    ): List<CryptoDepositIntent>
}
