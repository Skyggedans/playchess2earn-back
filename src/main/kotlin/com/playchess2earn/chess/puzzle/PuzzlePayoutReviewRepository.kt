package com.playchess2earn.chess.puzzle

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.transaction.annotation.Transactional
import java.time.Instant

interface PuzzlePayoutReviewRepository : JpaRepository<PuzzlePayoutReview, Long> {
    fun findByPlayerId(playerId: Long): PuzzlePayoutReview?

    fun findByStatusOrderByCreatedAtAsc(status: PuzzlePayoutStatus): List<PuzzlePayoutReview>

    /**
     * Moves a review out of UNDER_REVIEW, or does nothing: 1 when this call
     * decided it, 0 when somebody already had. The conditional update is the
     * lock — the automatic check and an admin racing on one payout wait on
     * the row, and the second finds it decided.
     */
    @Transactional
    @Modifying
    @Query(
        """
            update PuzzlePayoutReview r
            set r.status = :to, r.decidedBy = :decidedBy, r.decidedAt = :decidedAt, r.refuseReason = :reason
            where r.id = :id and r.status = com.playchess2earn.chess.puzzle.PuzzlePayoutStatus.UNDER_REVIEW
        """,
    )
    fun claim(
        @Param("id") id: Long,
        @Param("to") to: PuzzlePayoutStatus,
        @Param("decidedBy") decidedBy: Long?,
        @Param("decidedAt") decidedAt: Instant,
        @Param("reason") reason: String?,
    ): Int
}
