package com.playchess2earn.chess.crypto

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.util.Date

interface CryptoWithdrawalRepository :
    JpaRepository<CryptoWithdrawal, Long>,
    CryptoWithdrawalRowLock {
    fun findAllByStatus(status: CryptoWithdrawalStatus): List<CryptoWithdrawal>

    /**
     * The withdrawals in [status], oldest first, and of two filed at one
     * instant the lower id first: one total order, as the lobby list keeps
     * (EG-374). The order the payout sender sends approved ones in.
     */
    fun findAllByStatusOrderByCreatedAtAscIdAsc(status: CryptoWithdrawalStatus): List<CryptoWithdrawal>

    /**
     * The requests waiting for a person, oldest in the queue first and of two
     * that joined at one instant the lower id first: the admin queue, in the
     * order [countQueuedAhead] counts them in (EG-586). Unlike the payout
     * sender's order, which is by filing time, this one is by [CryptoWithdrawal.queuedAt]:
     * a request released from AWAITING_KYC or from a hold joins the queue
     * when it is released, not when it was first filed.
     *
     * A row with no queue time joined at its filing time. During a rolling
     * deploy a replica that predates the column still files requests without
     * one, and those would otherwise sort last, behind everyone filed after.
     */
    @Query(
        """
        select w
        from CryptoWithdrawal w
        where w.status = :status
        order by coalesce(w.queuedAt, w.createdAt), w.id
        """,
    )
    fun findAllByStatusInQueueOrder(
        @Param("status") status: CryptoWithdrawalStatus,
    ): List<CryptoWithdrawal>

    /**
     * How many requests waiting for a person, of every user, joined the queue
     * before the one queued at [queuedAt] with [id]. Held requests, by a
     * review or by a timed hold, are not in the queue and are not counted.
     * One that joined at the same instant counts when its id is lower, so two
     * requests never share a place. A row with no queue time joined at its
     * filing time, as in [findAllByStatusInQueueOrder].
     */
    @Query(
        """
        select count(w)
        from CryptoWithdrawal w
        where w.status = com.playchess2earn.chess.crypto.CryptoWithdrawalStatus.REQUESTED
          and w.holdReason is null
          and w.autoApproveAfter is null
          and (
            coalesce(w.queuedAt, w.createdAt) < :queuedAt
            or (coalesce(w.queuedAt, w.createdAt) = :queuedAt and w.id < :id)
          )
        """,
    )
    fun countQueuedAhead(
        @Param("queuedAt") queuedAt: Date,
        @Param("id") id: Long,
    ): Long

    /**
     * Claims an approved withdrawal for the transaction about to carry it: the
     * row becomes PROCESSING and names [txHash], and on ETH its [nonce] and
     * signed [rawTx]. 1 when it was claimed; 0 when it is no longer APPROVED or
     * already names a transaction, and then nothing may be sent for it.
     *
     * The processor lists the approved withdrawals once per tick and the sender
     * takes each in turn. It used to save the copy it had been handed as
     * PROCESSING, so an admin's reject that committed in between was written
     * over: the money handed back by the reject, and then sent too (EG-581).
     * This update decides on the row as it is. Of a claim and a reject at once,
     * the second waits on the first's row lock, and Postgres checks the row
     * again once the first commits: a reject first leaves nothing to claim, a
     * claim first leaves nothing the reject may touch.
     *
     * Called out of any transaction, as the processor calls it, it commits on
     * return, before the caller sends: the row names the transaction before it
     * leaves (EG-514). A bulk update skips `@UpdateTimestamp`, hence [now].
     */
    @Modifying
    @Transactional
    @Query(
        """
        update CryptoWithdrawal w
           set w.status = com.playchess2earn.chess.crypto.CryptoWithdrawalStatus.PROCESSING,
               w.txHash = :txHash,
               w.nonce = :nonce,
               w.rawTx = :rawTx,
               w.submittedAt = :submittedAt,
               w.updatedAt = :now
         where w.id = :id
           and w.status = com.playchess2earn.chess.crypto.CryptoWithdrawalStatus.APPROVED
           and w.txHash is null
        """,
    )
    fun claimForBroadcast(
        @Param("id") id: Long,
        @Param("txHash") txHash: String,
        @Param("nonce") nonce: Long?,
        @Param("rawTx") rawTx: String?,
        @Param("submittedAt") submittedAt: Date,
        @Param("now") now: Date,
    ): Int

    /**
     * Puts back a claim whose transaction never left: the node refused it, or
     * the broadcast failed. The row is APPROVED again with no transaction, for
     * the next tick to send. 1 when it was put back; 0 when the row no longer
     * holds the claim that named [txHash], and then it is left as it is.
     */
    @Modifying
    @Transactional
    @Query(
        """
        update CryptoWithdrawal w
           set w.status = com.playchess2earn.chess.crypto.CryptoWithdrawalStatus.APPROVED,
               w.txHash = null,
               w.nonce = null,
               w.rawTx = null,
               w.submittedAt = null,
               w.updatedAt = :now
         where w.id = :id
           and w.status = com.playchess2earn.chess.crypto.CryptoWithdrawalStatus.PROCESSING
           and w.txHash = :txHash
        """,
    )
    fun releaseClaim(
        @Param("id") id: Long,
        @Param("txHash") txHash: String,
        @Param("now") now: Date,
    ): Int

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

    /**
     * A user's withdrawals in one status: the settled payouts the
     * auto-withdrawal whitelist is drawn from, and the request waiting for
     * the identity check (EG-587).
     */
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

    /**
     * Wallet addresses more than one account has withdrawn to or deposited
     * from, each with the accounts, lower-cased (EG-844). A cheap sign of one
     * person behind several accounts — for a reviewer, never a block: an
     * exchange's hot wallet is shared by strangers.
     */
    @Query(nativeQuery = true, value = """
        select addr as address, string_agg(distinct cast(user_id as text), ',') as userIds
        from (
            select lower(to_address) as addr, user_id from crypto_withdrawals
            union all
            select lower(from_address), user_id from crypto_deposits where from_address is not null
        ) x
        group by addr
        having count(distinct user_id) > 1
        order by addr
        """)
    fun findSharedAddresses(): List<CryptoSharedAddress>

    /** How many such addresses there are, for the alert (EG-844). */
    @Query(nativeQuery = true, value = """
        select count(*) from (
        select addr as address, string_agg(distinct cast(user_id as text), ',') as userIds
        from (
            select lower(to_address) as addr, user_id from crypto_withdrawals
            union all
            select lower(from_address), user_id from crypto_deposits where from_address is not null
        ) x
        group by addr
        having count(distinct user_id) > 1
        order by addr
        ) shared
        """)
    fun countSharedAddresses(): Long
}

/** A wallet address and the accounts that used it, comma-separated (EG-844). */
interface CryptoSharedAddress {
    val address: String
    val userIds: String
}
