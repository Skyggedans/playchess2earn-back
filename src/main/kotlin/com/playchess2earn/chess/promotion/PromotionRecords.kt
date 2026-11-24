package com.playchess2earn.chess.promotion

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
 * One player in one campaign: how many pawns they have spent.
 *
 * Opened by a conflict-safe insert and then locked, so two attempts started at
 * once by the same player queue on this row and the second sees the pawn the
 * first spent.
 */
@Entity
@Table(
    name = "promotion_participants",
    uniqueConstraints = [
        UniqueConstraint(name = "uq_promotion_participants", columnNames = ["campaign_id", "user_id"]),
    ],
)
class PromotionParticipant(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null,
    @Column(name = "campaign_id", nullable = false)
    val campaignId: Long,
    @Column(name = "user_id", nullable = false)
    val userId: Long,
    @Column(name = "attempts_used", nullable = false)
    val attemptsUsed: Int = 0,
) : AbstractEntity()

fun PromotionParticipant.copy(
    attemptsUsed: Int = this.attemptsUsed,
    createdAt: Date? = this.createdAt,
): PromotionParticipant =
    PromotionParticipant(
        id = this.id,
        campaignId = this.campaignId,
        userId = this.userId,
        attemptsUsed = attemptsUsed,
    ).apply {
        this.createdAt = createdAt
    }

/**
 * One pawn's run up the board.
 *
 * [clientAttemptId] is the client's own key for the start request, unique per
 * player and campaign, so a retried start hands back this attempt rather than
 * spending a second pawn.
 */
@Entity
@Table(
    name = "promotion_attempts",
    uniqueConstraints = [
        UniqueConstraint(
            name = "uq_promotion_attempts_client",
            columnNames = ["campaign_id", "user_id", "client_attempt_id"],
        ),
    ],
    indexes = [
        Index(name = "idx_promotion_attempts_user", columnList = "campaign_id, user_id, started_at"),
    ],
)
class PromotionAttempt(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null,
    @Column(name = "campaign_id", nullable = false)
    val campaignId: Long,
    @Column(name = "user_id", nullable = false)
    val userId: Long,
    @Column(name = "client_attempt_id", nullable = false, length = 64)
    val clientAttemptId: String,
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    val status: PromotionAttemptStatus = PromotionAttemptStatus.IN_PROGRESS,
    /** The pawn's rank, 2 to 8. */
    @Column(name = "pawn_rank", nullable = false)
    val rank: Int = PawnPromotionConfig.START_RANK,
    /** The piece it became; null until it is promoted. */
    @Enumerated(EnumType.STRING)
    @Column(name = "promoted_tier", length = 16)
    val promotedTier: PrizeTier? = null,
    @Column(name = "started_at", nullable = false)
    val startedAt: Instant,
    @Column(name = "finished_at")
    val finishedAt: Instant? = null,
) : AbstractEntity()

fun PromotionAttempt.copy(
    status: PromotionAttemptStatus = this.status,
    rank: Int = this.rank,
    promotedTier: PrizeTier? = this.promotedTier,
    finishedAt: Instant? = this.finishedAt,
    createdAt: Date? = this.createdAt,
): PromotionAttempt =
    PromotionAttempt(
        id = this.id,
        campaignId = this.campaignId,
        userId = this.userId,
        clientAttemptId = this.clientAttemptId,
        status = status,
        rank = rank,
        promotedTier = promotedTier,
        startedAt = this.startedAt,
        finishedAt = finishedAt,
    ).apply {
        this.createdAt = createdAt
    }

/**
 * One step of an attempt, kept for audit: which step, the roll the server
 * drew, what it did, and the piece roll when it promoted.
 *
 * Append-only. [clientStepId] makes a retried step hand back this row instead
 * of rolling again — the client can repeat a request, never re-roll one.
 */
@Entity
@Table(
    name = "promotion_steps",
    uniqueConstraints = [
        UniqueConstraint(name = "uq_promotion_steps_number", columnNames = ["attempt_id", "step_number"]),
        UniqueConstraint(name = "uq_promotion_steps_client", columnNames = ["attempt_id", "client_step_id"]),
    ],
)
class PromotionStep(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null,
    @Column(name = "attempt_id", nullable = false)
    val attemptId: Long,
    /** 1 for the step from rank 2 to 3, 6 for the one to the eighth rank. */
    @Column(name = "step_number", nullable = false)
    val stepNumber: Int,
    @Column(name = "client_step_id", nullable = false, length = 64)
    val clientStepId: String,
    @Column(name = "from_rank", nullable = false)
    val fromRank: Int,
    /** 0..9999, drawn from SecureRandom and compared with the step's odds. */
    @Column(nullable = false)
    val roll: Int,
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    val outcome: PromotionStepOutcome,
    /** 0..total weight − 1, drawn only when this step reached the eighth rank. */
    @Column(name = "piece_roll")
    val pieceRoll: Int? = null,
    @Enumerated(EnumType.STRING)
    @Column(name = "promoted_tier", length = 16)
    val promotedTier: PrizeTier? = null,
) : AbstractEntity()

/**
 * A prize as it was issued: the tier, what the table said it was worth, and
 * what was actually paid — credits or a trophy when a cap or the budget
 * turned the cash away ([fallbackReason]).
 */
@Entity
@Table(
    name = "promotion_prizes",
    indexes = [
        Index(name = "idx_promotion_prizes_campaign_tier", columnList = "campaign_id, tier, kind"),
        Index(name = "idx_promotion_prizes_campaign_created", columnList = "campaign_id, created_at"),
        Index(name = "idx_promotion_prizes_attempt", columnList = "attempt_id"),
    ],
)
class PromotionPrize(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null,
    @Column(name = "campaign_id", nullable = false)
    val campaignId: Long,
    @Column(name = "attempt_id", nullable = false)
    val attemptId: Long,
    @Column(name = "step_id", nullable = false)
    val stepId: Long,
    @Column(name = "user_id", nullable = false)
    val userId: Long,
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    val tier: PrizeTier,
    /** What was issued: CASH, or TROPHY — configured so, or fallen back to. */
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    val kind: PrizeKind,
    /** What the prize table said a cash tier pays; null for a trophy tier. */
    @Column(name = "configured_amount_usd", precision = 38, scale = 2)
    val configuredAmountUsd: BigDecimal? = null,
    /** What was granted; zero for a trophy. */
    @Column(name = "paid_amount_usd", nullable = false, precision = 38, scale = 2)
    val paidAmountUsd: BigDecimal = BigDecimal.ZERO,
    @Enumerated(EnumType.STRING)
    @Column(name = "fallback_reason", length = 32)
    val fallbackReason: PrizeFallbackReason? = null,
    @Column(name = "bonus_grant_id")
    val bonusGrantId: Long? = null,
    /** AI analysis credits paid; set only for [PrizeKind.AI_CREDITS]. */
    @Column
    val credits: Int? = null,
) : AbstractEntity()

fun PromotionPrize.copy(
    bonusGrantId: Long? = this.bonusGrantId,
    createdAt: Date? = this.createdAt,
): PromotionPrize =
    PromotionPrize(
        id = this.id,
        campaignId = this.campaignId,
        attemptId = this.attemptId,
        stepId = this.stepId,
        userId = this.userId,
        tier = this.tier,
        kind = this.kind,
        configuredAmountUsd = this.configuredAmountUsd,
        paidAmountUsd = this.paidAmountUsd,
        fallbackReason = this.fallbackReason,
        bonusGrantId = bonusGrantId,
        credits = this.credits,
    ).apply {
        this.createdAt = createdAt
    }
