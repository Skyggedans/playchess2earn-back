package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.FetchType
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Index
import jakarta.persistence.JoinColumn
import jakarta.persistence.ManyToOne
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import java.util.Date

/**
 * One promo code, from a pool the brand supplied, handed to one player.
 *
 * ### Why a pool and not a generator
 *
 * A code the platform invents means nothing at the brand's till. These are the
 * brand's own codes, pasted in when the mission is created, and handing one out
 * is allocation rather than creation — which is also what makes a code mission
 * finite without a money budget behind it.
 *
 * `Sponsor.perkCode` — the one static code every visitor copies — stays what it
 * is: a display perk that gates nothing. This is the opposite: one code, one
 * player, spent.
 *
 * `UNIQUE (mission_id, code)` stops the same code being pasted twice into one
 * pool. `UNIQUE (mission_id, claimed_by_user_id)` is the real guard: one player
 * takes at most one code from a mission, enforced by the database rather than
 * by whoever writes the next claim path.
 */
@Entity
@Table(
    name = "sponsor_promo_codes",
    uniqueConstraints = [
        UniqueConstraint(name = "uq_sponsor_promo_codes_code", columnNames = ["mission_id", "code"]),
        UniqueConstraint(
            name = "uq_sponsor_promo_codes_player",
            columnNames = ["mission_id", "claimed_by_user_id"],
        ),
    ],
    indexes = [Index(name = "idx_sponsor_promo_codes_free", columnList = "mission_id, claimed_by_user_id")],
)
class SponsorPromoCode(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "mission_id", nullable = false)
    val mission: SponsorMission,

    @Column(nullable = false, length = 64)
    val code: String,

    /** Null while the code is still in the pool. */
    @Column(name = "claimed_by_user_id")
    val claimedByUserId: Long? = null,

    @Column(name = "claimed_at")
    val claimedAt: Date? = null,
) : AbstractEntity()

fun SponsorPromoCode.copy(
    claimedByUserId: Long? = this.claimedByUserId,
    claimedAt: Date? = this.claimedAt,
): SponsorPromoCode = SponsorPromoCode(
    id = this.id,
    mission = this.mission,
    code = this.code,
    claimedByUserId = claimedByUserId,
    claimedAt = claimedAt,
).apply {
    this.createdAt = this@copy.createdAt
    this.updatedAt = this@copy.updatedAt
}
