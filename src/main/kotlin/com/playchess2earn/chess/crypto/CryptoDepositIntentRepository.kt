package com.playchess2earn.chess.crypto

import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.math.BigDecimal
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

    /**
     * What this user has already promised to send and not yet had credited,
     * ignoring the network/token pair about to supersede its own open row.
     *
     * Only `responsible` cares: a deposit cap counts what LANDS, so three open
     * $500 intents would each pass on their own and $1,500 would arrive. Summed
     * here rather than there because only this module knows what an intent is.
     */
    @Query(
        """
        select coalesce(sum(i.expectedAmountUsd), 0)
        from CryptoDepositIntent i
        where i.user.id = :userId and i.status = :status and i.expiresAt > :now
          and not (i.network = :network and i.token = :token)
        """,
    )
    fun sumOpenExpectedUsdExcluding(
        @Param("userId") userId: Long,
        @Param("status") status: CryptoDepositIntentStatus,
        @Param("now") now: Date,
        @Param("network") network: CryptoNetwork,
        @Param("token") token: CryptoToken,
    ): BigDecimal
}
