package com.playchess2earn.chess.puzzle

import com.playchess2earn.chess.PostgresRepositoryTest
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.math.BigDecimal
import java.time.Instant

/**
 * The payout review queue against Postgres (EG-824). A decision is a
 * conditional update out of UNDER_REVIEW, so the automatic check and a
 * moderator racing on one payout move it exactly once.
 */
class PuzzlePayoutReviewRepositoryTest : PostgresRepositoryTest() {
    @Autowired private lateinit var reviews: PuzzlePayoutReviewRepository

    @Autowired private lateinit var entityManager: EntityManager

    private fun review(
        playerId: Long,
        status: PuzzlePayoutStatus = PuzzlePayoutStatus.UNDER_REVIEW,
    ) = reviews.save(
        PuzzlePayoutReview(
            sessionId = "s$playerId",
            playerId = playerId,
            userId = playerId,
            amount = BigDecimal("8.00"),
            riskScore = 12,
            reasons = "",
            status = status,
        ),
    )

    @Test
    fun `a payout is decided exactly once`() {
        val id = review(1L).id!!

        entityManager.flush()

        assertThat(reviews.claim(id, PuzzlePayoutStatus.CREDITED, null, Instant.now(), null)).isEqualTo(1)
        assertThat(reviews.claim(id, PuzzlePayoutStatus.REFUSED, 99L, Instant.now(), "late")).isZero()

        entityManager.clear()

        val decided = reviews.findById(id).orElseThrow()

        assertThat(decided.status).isEqualTo(PuzzlePayoutStatus.CREDITED)
        assertThat(decided.decidedAt).isNotNull()
        assertThat(decided.refuseReason).isNull()
    }

    @Test
    fun `the queue holds what is still under review and one row per seat`() {
        review(1L)
        review(2L, PuzzlePayoutStatus.CREDITED)
        review(3L)

        entityManager.flush()

        assertThat(reviews.findByStatusOrderByCreatedAtAsc(PuzzlePayoutStatus.UNDER_REVIEW).map { it.playerId })
            .containsExactly(1L, 3L)
        assertThat(reviews.findByPlayerId(2L)?.status).isEqualTo(PuzzlePayoutStatus.CREDITED)
    }
}
