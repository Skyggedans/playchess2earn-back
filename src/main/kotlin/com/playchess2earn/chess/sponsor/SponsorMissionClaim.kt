package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.FetchType
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Index
import jakarta.persistence.JoinColumn
import jakarta.persistence.ManyToOne
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import java.math.BigDecimal
import java.time.LocalDate
import java.util.Date

/**
 * One player's standing on one mission, for one period.
 *
 * ### `UNIQUE (mission_id, user_id, period)` is the idempotency mechanism
 *
 * Not a check in a service — a constraint in the database. Every progress path
 * upserts against it, so two nodes racing the same event lose to Postgres
 * rather than to a `findBy` that both saw as empty.
 *
 * [period] carries both caps in one column: the calendar day for a mission with
 * a per-day ceiling, and [ONCE] — a fixed sentinel date — for one that pays a
 * player once, ever. One constraint then expresses "once per day" and "once
 * per player" without a second index or a nullable column that Postgres would
 * treat as always-distinct.
 *
 * ### Progress is absolute
 *
 * [progress] is written as `max(progress, observed)`, never `progress + 1`. The
 * events that drive it re-publish, and an increment per delivery would pay
 * twice for one afternoon. See [MissionSignal].
 */
@Entity
@Table(
    name = "sponsor_mission_claims",
    uniqueConstraints = [
        UniqueConstraint(
            name = "uq_sponsor_mission_claims_player_period",
            columnNames = ["mission_id", "user_id", "period"],
        ),
    ],
    indexes = [
        Index(name = "idx_sponsor_mission_claims_user", columnList = "user_id, state"),
    ],
)
class SponsorMissionClaim(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "mission_id", nullable = false)
    val mission: SponsorMission,

    @Column(name = "user_id", nullable = false)
    val userId: Long,

    /** The calendar day, or [ONCE] for a mission that pays once per player. */
    @Column(nullable = false)
    val period: LocalDate,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    val state: MissionClaimState = MissionClaimState.ACTIVE,

    @Column(nullable = false)
    val progress: Int = 0,

    /** What was promised when this became claimable. */
    @Column(nullable = false, precision = 19, scale = 2)
    val amount: BigDecimal = BigDecimal.ZERO,

    @Column(name = "became_claimable_at")
    val becameClaimableAt: Date? = null,

    @Column(name = "paid_at")
    val paidAt: Date? = null,

    @Column(name = "expired_at")
    val expiredAt: Date? = null,
) : AbstractEntity() {
    companion object {
        /**
         * The period of a mission that pays a player once and no more.
         *
         * A real date rather than null: Postgres treats nulls as distinct in a
         * unique index, so a nullable period would let the same player hold any
         * number of "once" claims.
         */
        val ONCE: LocalDate = LocalDate.of(1970, 1, 1)
    }
}

fun SponsorMissionClaim.copy(
    state: MissionClaimState = this.state,
    progress: Int = this.progress,
    amount: BigDecimal = this.amount,
    becameClaimableAt: Date? = this.becameClaimableAt,
    paidAt: Date? = this.paidAt,
    expiredAt: Date? = this.expiredAt,
): SponsorMissionClaim = SponsorMissionClaim(
    id = this.id,
    mission = this.mission,
    userId = this.userId,
    period = this.period,
    state = state,
    progress = progress,
    amount = amount,
    becameClaimableAt = becameClaimableAt,
    paidAt = paidAt,
    expiredAt = expiredAt,
).apply {
    this.createdAt = this@copy.createdAt
    this.updatedAt = this@copy.updatedAt
}
