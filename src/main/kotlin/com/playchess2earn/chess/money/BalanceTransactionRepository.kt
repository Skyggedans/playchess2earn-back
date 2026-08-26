package com.playchess2earn.chess.money

import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.math.BigDecimal
import java.util.Date


interface BalanceTransactionRepository : JpaRepository<BalanceTransaction, Long> {
    fun findAllByUserIdOrderByCreatedAtDesc(userId: Long): List<BalanceTransaction>

    fun findAllByReferenceTypeAndReferenceId(
        referenceType: String,
        referenceId: String,
    ): List<BalanceTransaction>

    /**
     * Signed sum of [types] since [since]. `coalesce` so a user with no
     * transactions sums to zero rather than null — the same shape as
     * `CryptoWithdrawalRepository.sumAmountUsdSince`.
     *
     * Which types to pass is the caller's decision and a load-bearing one:
     * `GAME_RESERVE` and `GAME_RESERVE_RELEASE` are escrow moves, not
     * settlement, and including them would read as a loss the moment a stake is
     * posted and as even once it settles.
     */
    @Query(
        """
        select coalesce(sum(t.amount), 0)
        from BalanceTransaction t
        where t.user.id = :userId and t.type in :types and t.createdAt >= :since
        """,
    )
    fun sumAmountSince(
        @Param("userId") userId: Long,
        @Param("types") types: Collection<BalanceTxType>,
        @Param("since") since: Date,
    ): BigDecimal

    /**
     * Signed sum of [types] over all time — [sumAmountSince]'s twin, without a
     * sentinel epoch at the call site.
     *
     * Which types to pass is the caller's decision on exactly the same terms;
     * see [sumAmountSince]. Served by `idx_balance_transactions_user` on its
     * leading column.
     */
    @Query(
        """
        select coalesce(sum(t.amount), 0)
        from BalanceTransaction t
        where t.user.id = :userId and t.type in :types
        """,
    )
    fun sumAmountByType(
        @Param("userId") userId: Long,
        @Param("types") types: Collection<BalanceTxType>,
    ): BigDecimal

    /**
     * One cursor page of a user's ledger, newest first — [before] exclusive, or
     * the newest page when it is null.
     *
     * A cursor rather than an offset because the caller merges this with other
     * sources: an offset would slide as new rows land at the head. Paged rather
     * than filtered in memory because a heavy account's ledger is unbounded and
     * this endpoint is public.
     *
     * The cursor-less first page is [findByTypeNewest], a second query rather
     * than a null parameter here: an untyped `? is null` leaves Postgres unable
     * to infer the parameter's type, and a far-future sentinel is worse still —
     * `Date(Long.MAX_VALUE)` is year 292278994, which Postgres rejects with
     * "timestamp out of range".
     */
    @Query(
        """
        select t
        from BalanceTransaction t
        where t.user.id = :userId
          and t.type in :types
          and t.createdAt < :before
        order by t.createdAt desc
        """,
    )
    fun findByTypeBefore(
        @Param("userId") userId: Long,
        @Param("types") types: Collection<BalanceTxType>,
        @Param("before") before: Date,
        pageable: Pageable,
    ): List<BalanceTransaction>

    /** The newest page — see [findByTypeBefore] for why this is its own query. */
    @Query(
        """
        select t
        from BalanceTransaction t
        where t.user.id = :userId and t.type in :types
        order by t.createdAt desc
        """,
    )
    fun findByTypeNewest(
        @Param("userId") userId: Long,
        @Param("types") types: Collection<BalanceTxType>,
        pageable: Pageable,
    ): List<BalanceTransaction>

    /**
     * The references this user still has money escrowed against — one row per
     * (referenceType, referenceId) whose reserves outweigh its releases.
     *
     * Reserves are written negative and releases positive, so a still-held
     * reference sums below zero and a settled one sums to exactly zero. Pass
     * only the two escrow types: any settlement row in [types] would drag a
     * closed reference back under zero and count a finished game as live.
     *
     * The balance row stays the authority on the amount; this only answers how
     * many stakes that amount is spread across.
     */
    @Query(
        """
        select t.referenceId
        from BalanceTransaction t
        where t.user.id = :userId and t.type in :types and t.referenceId is not null
        group by t.referenceType, t.referenceId
        having sum(t.amount) < 0
        """,
    )
    fun findOpenEscrowReferences(
        @Param("userId") userId: Long,
        @Param("types") types: Collection<BalanceTxType>,
    ): List<String>

    @Query(
        """
        select count(t)
        from BalanceTransaction t
        where t.user.id = :userId and t.type in :types and t.createdAt >= :since
        """,
    )
    fun countSince(
        @Param("userId") userId: Long,
        @Param("types") types: Collection<BalanceTxType>,
        @Param("since") since: Date,
    ): Long
}
