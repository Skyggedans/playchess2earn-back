package com.playchess2earn.chess.crypto

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.math.BigDecimal
import java.util.Date

interface CryptoDepositRepository : JpaRepository<CryptoDeposit, Long> {
    fun findByNetworkAndTxHashAndLogIndex(
        network: CryptoNetwork,
        txHash: String,
        logIndex: Int,
    ): CryptoDeposit?

    fun findAllByStatus(status: CryptoDepositStatus): List<CryptoDeposit>

    fun findAllByUserIdOrderByCreatedAtDesc(userId: Long): List<CryptoDeposit>

    fun findAllByNetworkAndStatusIn(
        network: CryptoNetwork,
        statuses: Collection<CryptoDepositStatus>,
    ): List<CryptoDeposit>

    /**
     * Sweep variant that eagerly loads the deposit address. The sweep runs on a
     * scheduler thread (no Open-Session-In-View) and reads `address.address` /
     * `address.derivationIndex` off each detached deposit — a plain lazy load
     * would throw `LazyInitializationException`. The join fetch initialises the
     * association up front so the slow on-chain work needs no open session.
     */
    @Query(
        "select d from CryptoDeposit d join fetch d.address " +
            "where d.network = :network and d.status in :statuses",
    )
    fun findAllForSweep(
        @Param("network") network: CryptoNetwork,
        @Param("statuses") statuses: Collection<CryptoDepositStatus>,
    ): List<CryptoDeposit>

    fun findAllByIntentIdOrderByCreatedAtAsc(intentId: Long): List<CryptoDeposit>

    /**
     * Transfers onto this user's address for this network that landed after
     * [createdAt] and matched no intent — the wrong-token and after-the-window
     * arrivals. Without these the wizard would sit on "waiting" while the
     * balance visibly rises, which reads as lost money.
     */
    fun findAllByUserIdAndNetworkAndIntentIsNullAndCreatedAtAfterOrderByCreatedAtAsc(
        userId: Long,
        network: CryptoNetwork,
        createdAt: Date,
    ): List<CryptoDeposit>

    fun countByStatusIn(statuses: Collection<CryptoDepositStatus>): Long

    @Query("select coalesce(sum(d.amountUsd), 0) from CryptoDeposit d where d.status in :statuses")
    fun sumAmountUsdByStatusIn(
        @Param("statuses") statuses: Collection<CryptoDepositStatus>,
    ): BigDecimal
}
