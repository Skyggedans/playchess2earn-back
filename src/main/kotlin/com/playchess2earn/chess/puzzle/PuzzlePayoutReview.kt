package com.playchess2earn.chess.puzzle

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Index
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import java.math.BigDecimal
import java.time.Instant
import java.util.Date

/**
 * Where a seat's paid-puzzle winnings stand (EG-824).
 *
 * [NONE] is every seat with nothing held: a loss, a refund, a free session, or
 * a payout that did not exceed the stake it returned.
 */
enum class PuzzlePayoutStatus {
    NONE,
    UNDER_REVIEW,
    CREDITED,
    REFUSED,
}

/**
 * One seat's paid-puzzle winnings waiting on the fair-play review (EG-824).
 *
 * Settlement no longer credits winnings: it returns the winner's stake and
 * writes this row for [amount] — what they won over it. The automatic check
 * credits it when the risk is low and the amount small; otherwise it waits for
 * an admin. Until then the money exists nowhere on the player's balance, so it
 * can be neither withdrawn nor staked, and the wallet shows no row for it.
 *
 * [decidedBy] is the admin's user id, null for the automatic check.
 */
@Entity
@Table(
    name = "puzzle_payout_reviews",
    uniqueConstraints = [UniqueConstraint(name = "uq_puzzle_payout_reviews_player", columnNames = ["player_id"])],
    indexes = [Index(name = "idx_puzzle_payout_reviews_status", columnList = "status, created_at")],
)
class PuzzlePayoutReview(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null,
    @Column(name = "session_id", nullable = false, length = 16)
    val sessionId: String,
    @Column(name = "player_id", nullable = false)
    val playerId: Long,
    @Column(name = "user_id", nullable = false)
    val userId: Long,
    @Column(nullable = false, precision = 19, scale = 2)
    val amount: BigDecimal,
    /** The seat's fair-play reading at settlement, 0..100; null when it was not scored. */
    @Column(name = "risk_score")
    val riskScore: Int? = null,
    /** The reading's reasons, comma-separated. */
    @Column(nullable = false, length = 255)
    val reasons: String = "",
    @Column(nullable = false, length = 16)
    @Enumerated(EnumType.STRING)
    val status: PuzzlePayoutStatus = PuzzlePayoutStatus.UNDER_REVIEW,
    @Column(name = "decided_by")
    val decidedBy: Long? = null,
    @Column(name = "decided_at")
    val decidedAt: Instant? = null,
    @Column(name = "refuse_reason", length = 500)
    val refuseReason: String? = null,
    /** The Tribunal case a refusal opened. */
    @Column(name = "case_id")
    val caseId: Long? = null,
) : AbstractEntity()

fun PuzzlePayoutReview.copy(
    status: PuzzlePayoutStatus = this.status,
    decidedBy: Long? = this.decidedBy,
    decidedAt: Instant? = this.decidedAt,
    refuseReason: String? = this.refuseReason,
    caseId: Long? = this.caseId,
    createdAt: Date? = this.createdAt,
    updatedAt: Date? = this.updatedAt,
): PuzzlePayoutReview =
    PuzzlePayoutReview(
        id = this.id,
        sessionId = this.sessionId,
        playerId = this.playerId,
        userId = this.userId,
        amount = this.amount,
        riskScore = this.riskScore,
        reasons = this.reasons,
        status = status,
        decidedBy = decidedBy,
        decidedAt = decidedAt,
        refuseReason = refuseReason,
        caseId = caseId,
    ).apply {
        this.createdAt = createdAt
        this.updatedAt = updatedAt
    }
