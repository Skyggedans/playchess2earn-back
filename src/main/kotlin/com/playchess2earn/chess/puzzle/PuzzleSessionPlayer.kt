package com.playchess2earn.chess.puzzle

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import com.playchess2earn.chess.user.User
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.FetchType
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.JoinColumn
import jakarta.persistence.ManyToOne
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import java.math.BigDecimal
import java.time.Instant
import java.util.Date

/**
 * One participant's seat in a session, and the running scoreboard the server
 * keeps for them.
 *
 * Every counter here is server-owned. The client renders these values and never
 * computes them, which is what stops a tampered client from asserting a score.
 */
@Entity
@Table(
    name = "puzzle_session_players",
    uniqueConstraints = [
        UniqueConstraint(name = "uq_puzzle_session_players", columnNames = ["session_id", "user_id"]),
    ],
)
class PuzzleSessionPlayer(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "session_id", referencedColumnName = "id", nullable = false)
    val session: PuzzleSession,
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", referencedColumnName = "id", nullable = false)
    val user: User,
    @Column(nullable = false)
    val seat: Int = 0,
    @Column(nullable = false)
    val score: Int = 0,
    @Column(nullable = false)
    val solved: Int = 0,
    @Column(nullable = false)
    val misses: Int = 0,
    /** Consecutive solves, reset by a miss. Drives the scoring multiplier. */
    @Column(nullable = false)
    val combo: Int = 0,
    @Column(name = "hints_used", nullable = false)
    val hintsUsed: Int = 0,
    /** Finishing rank in a ranked field; null in solo and duel modes. */
    @Column
    val place: Int? = null,
    @Column(nullable = false)
    @Enumerated(EnumType.STRING)
    val outcome: PuzzlePlayerOutcome = PuzzlePlayerOutcome.PENDING,
    @Column(nullable = false, precision = 19, scale = 2)
    val payout: BigDecimal = BigDecimal.ZERO,
    @Column(name = "rating_before")
    val ratingBefore: Double? = null,
    @Column(name = "rating_after")
    val ratingAfter: Double? = null,
    @Column(name = "finished_at")
    val finishedAt: Instant? = null,
    /**
     * The fair-play reading of this player when the session settled (EG-818),
     * 0..100; null for a free session or one settled before the score existed.
     */
    @Column(name = "risk_score")
    val riskScore: Int? = null,
    /** [PuzzleRiskReason] names, comma-separated. */
    @Column(name = "risk_reasons", length = 255)
    val riskReasons: String? = null,
    /** Where this seat's winnings stand in the fair-play review (EG-824). */
    @Column(name = "payout_status", nullable = false, length = 16)
    @Enumerated(EnumType.STRING)
    val payoutStatus: PuzzlePayoutStatus = PuzzlePayoutStatus.NONE,
) : AbstractEntity()

fun PuzzleSessionPlayer.copy(
    score: Int = this.score,
    solved: Int = this.solved,
    misses: Int = this.misses,
    combo: Int = this.combo,
    hintsUsed: Int = this.hintsUsed,
    place: Int? = this.place,
    outcome: PuzzlePlayerOutcome = this.outcome,
    payout: BigDecimal = this.payout,
    ratingBefore: Double? = this.ratingBefore,
    ratingAfter: Double? = this.ratingAfter,
    finishedAt: Instant? = this.finishedAt,
    riskScore: Int? = this.riskScore,
    riskReasons: String? = this.riskReasons,
    payoutStatus: PuzzlePayoutStatus = this.payoutStatus,
    createdAt: Date? = this.createdAt,
    updatedAt: Date? = this.updatedAt,
): PuzzleSessionPlayer =
    PuzzleSessionPlayer(
        id = this.id,
        session = this.session,
        user = this.user,
        seat = this.seat,
        score = score,
        solved = solved,
        misses = misses,
        combo = combo,
        hintsUsed = hintsUsed,
        place = place,
        outcome = outcome,
        payout = payout,
        ratingBefore = ratingBefore,
        ratingAfter = ratingAfter,
        finishedAt = finishedAt,
        riskScore = riskScore,
        riskReasons = riskReasons,
        payoutStatus = payoutStatus,
    ).apply {
        this.createdAt = createdAt
        this.updatedAt = updatedAt
    }
