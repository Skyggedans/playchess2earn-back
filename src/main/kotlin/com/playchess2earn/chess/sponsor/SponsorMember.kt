package com.playchess2earn.chess.sponsor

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
import jakarta.persistence.Index
import jakarta.persistence.JoinColumn
import jakarta.persistence.ManyToOne
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import java.util.Date

/**
 * A person who acts for a brand.
 *
 * [isBilling] marks the one member whose own balance carries the brand's
 * escrow. Exactly one per brand, enforced by a partial unique index rather than
 * by a column on [Sponsor]: a pointer from the parent would let a member row be
 * deleted out from under it, and the constraint has to survive a double submit.
 *
 * The billing member is a real, named human whose available balance genuinely
 * drops when the brand funds an event. The dashboard says so in those words —
 * "held for {Brand} by @{nickname}" — because pretending a company pool exists
 * would misdescribe whose money is at risk.
 */
@Entity
@Table(
    name = "sponsor_members",
    uniqueConstraints = [
        UniqueConstraint(name = "uq_sponsor_members", columnNames = ["sponsor_id", "user_id"]),
    ],
    indexes = [
        Index(name = "idx_sponsor_members_user", columnList = "user_id"),
    ],
)
class SponsorMember(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "sponsor_id", nullable = false)
    val sponsor: Sponsor,

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false)
    val user: User,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    val role: SponsorRole,

    /** The one member whose balance holds this brand's escrow. */
    @Column(name = "is_billing", nullable = false)
    val isBilling: Boolean = false,

    /** Scalar, no FK: the inviter may close their account without orphaning this row. */
    @Column(name = "invited_by_user_id")
    val invitedByUserId: Long? = null,

    @Column(name = "accepted_at")
    val acceptedAt: Date? = null,
) : AbstractEntity()

fun SponsorMember.copy(
    role: SponsorRole = this.role,
    isBilling: Boolean = this.isBilling,
    acceptedAt: Date? = this.acceptedAt,
): SponsorMember = SponsorMember(
    id = this.id,
    sponsor = this.sponsor,
    user = this.user,
    role = role,
    isBilling = isBilling,
    invitedByUserId = this.invitedByUserId,
    acceptedAt = acceptedAt,
).apply {
    this.createdAt = this@copy.createdAt
    this.updatedAt = this@copy.updatedAt
}
