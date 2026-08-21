package com.playchess2earn.chess.money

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
