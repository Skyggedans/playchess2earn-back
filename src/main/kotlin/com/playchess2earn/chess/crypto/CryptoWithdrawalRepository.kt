package com.playchess2earn.chess.crypto

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.math.BigDecimal
import java.util.Date

interface CryptoWithdrawalRepository :
    JpaRepository<CryptoWithdrawal, Long>,
    CryptoWithdrawalRowLock {
    fun findAllByStatus(status: CryptoWithdrawalStatus): List<CryptoWithdrawal>

    fun findAllByStatusOrderByCreatedAtAsc(status: CryptoWithdrawalStatus): List<CryptoWithdrawal>

    fun claimForBroadcast(
        id: Long,
        txHash: String,
        nonce: Long?,
        rawTx: String?,
        submittedAt: Date,
        now: Date,
    ): Int = TODO("EG-581: the claim lands with the fix")

    fun releaseClaim(
        id: Long,
        txHash: String,
        now: Date,
    ): Int = TODO("EG-581: the release lands with the fix")

    /**
     * Requests whose delayed hold has run out and which may now approve
     * themselves. Only a reputation-band hold sets `autoApproveAfter`, so this is
     * a narrow, mostly-empty set.
     */
    fun findAllByStatusAndAutoApproveAfterLessThanEqual(
        status: CryptoWithdrawalStatus,
        now: java.util.Date,
    ): List<CryptoWithdrawal>

    fun findAllByStatusIn(statuses: Collection<CryptoWithdrawalStatus>): List<CryptoWithdrawal>

    fun findAllByUserIdOrderByCreatedAtDesc(userId: Long): List<CryptoWithdrawal>

    /** Every settled payout for a user — the source of the auto-withdrawal whitelist. */
    fun findAllByUserIdAndStatus(
        userId: Long,
        status: CryptoWithdrawalStatus,
    ): List<CryptoWithdrawal>

    /** Total USD requested by a user since [since] in the states that count toward the daily limit. */
    @Query(
        """
        select coalesce(sum(w.amountUsd), 0)
        from CryptoWithdrawal w
        where w.user.id = :userId
          and w.status in :statuses
          and w.createdAt >= :since
        """,
    )
    fun sumAmountUsdSince(
        @Param("userId") userId: Long,
        @Param("statuses") statuses: Collection<CryptoWithdrawalStatus>,
        @Param("since") since: Date,
    ): BigDecimal

    /**
     * Everything this user has ever had leave, or is having leave now.
     *
     * The same shape as [sumAmountUsdSince] without the window, because the
     * no-verification allowance is a lifetime figure rather than a daily one.
     * Replayed rather than counted: a denormalised total would have to be
     * incremented on file, decremented on rejection and on an on-chain failure,
     * and re-derived after any manual repair — three write paths that can each
     * be wrong, against one query over the rows that are the truth.
     */
    @Query(
        """
        select coalesce(sum(w.amountUsd), 0)
        from CryptoWithdrawal w
        where w.user.id = :userId
          and w.status in :statuses
        """,
    )
    fun sumAmountUsd(
        @Param("userId") userId: Long,
        @Param("statuses") statuses: Collection<CryptoWithdrawalStatus>,
    ): BigDecimal

    /** Total USD currently held for in-flight withdrawals (for reconciliation). */
    @Query("select coalesce(sum(w.totalChargeUsd), 0) from CryptoWithdrawal w where w.status in :statuses")
    fun sumTotalChargeByStatusIn(
        @Param("statuses") statuses: Collection<CryptoWithdrawalStatus>,
    ): BigDecimal

    /**
     * The same total for one user — the withdrawal half of their pending
     * balance, which is what tells the wallet popover how much of the held
     * money is on its way out rather than staked in a game.
     */
    @Query(
        """
        select coalesce(sum(w.totalChargeUsd), 0)
        from CryptoWithdrawal w
        where w.user.id = :userId and w.status in :statuses
        """,
    )
    fun sumTotalChargeByUserAndStatusIn(
        @Param("userId") userId: Long,
        @Param("statuses") statuses: Collection<CryptoWithdrawalStatus>,
    ): BigDecimal

    fun countByUserIdAndStatusIn(
        userId: Long,
        statuses: Collection<CryptoWithdrawalStatus>,
    ): Long
}
