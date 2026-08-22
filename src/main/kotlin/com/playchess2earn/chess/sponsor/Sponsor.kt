package com.playchess2earn.chess.sponsor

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
import java.util.Date

/**
 * A company that funds events here.
 *
 * A brand is **not** a [User][com.playchess2earn.chess.user.User] and must never
 * become one. A shadow account per brand would leak into player search, into
 * ratings, into presence, into the profiles sitemap and into every notification
 * fan-out — and it would be able to sit down at a board. The invariant from the
 * design's board 1 is literal: a sponsor profile can never play and can never
 * bet. It is operated by real accounts through [SponsorMember], and every action
 * it takes is signed by one of them.
 *
 * There is no balance column here either. Money is held on the billing member's
 * own [UserBalance][com.playchess2earn.chess.money.UserBalance] under the
 * ordinary reserve/release path, so
 * [totalCustodyUsd][com.playchess2earn.chess.money.MoneyService.totalCustodyUsd]
 * stays the single answer to "how much do we hold". A second custody ledger for
 * brands is a follow-up with its own reconciliation story, not a column.
 *
 * The brand kit ([logoUrl], [accent], [name]) is snapshotted onto each sponsored
 * tournament at create time rather than joined at read time. A brand that
 * rebrands next year must not silently repaint the header of an event that ran
 * under the old mark.
 */
@Entity
@Table(
    name = "sponsors",
    uniqueConstraints = [
        UniqueConstraint(name = "uq_sponsors_slug", columnNames = ["slug"]),
    ],
    indexes = [
        Index(name = "idx_sponsors_status", columnList = "status, name"),
    ],
)
class Sponsor(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,

    /** The `/sponsor/{slug}` path segment. Stable for the brand's whole life. */
    @Column(nullable = false, length = 64)
    val slug: String,

    /** The wordmark, drawn as typed. */
    @Column(nullable = false, length = 80)
    val name: String,

    @Column(name = "legal_name", length = 160)
    val legalName: String? = null,

    @Column(length = 600)
    val about: String? = null,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    val category: SponsorCategory = SponsorCategory.OTHER,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    val status: SponsorStatus = SponsorStatus.DRAFT,

    /** Absolute URL into the public bucket, the shape `users.avatar_url` uses. */
    @Column(name = "logo_url", length = 512)
    val logoUrl: String? = null,

    /** `#rrggbb`, validated on the way in. Anything else is refused, not coerced. */
    @Column(length = 16)
    val accent: String? = null,

    @Column(length = 200)
    val website: String? = null,

    @Column(length = 120)
    val headquarters: String? = null,

    /**
     * The player perk, in its cheapest honest form: a code the brand prints and
     * the player copies. Redemption happens at the merchant and is invisible to
         * us, so nothing here counts one: the dashboard reports code copies, never
     * redemptions.
     */
    @Column(name = "perk_code", length = 40)
    val perkCode: String? = null,

    @Column(name = "perk_description", length = 300)
    val perkDescription: String? = null,

    @Column(name = "perk_valid_until")
    val perkValidUntil: Date? = null,

    @Column(name = "verified_at")
    val verifiedAt: Date? = null,

    /**
     * "Sponsor since March 2024" on the public page. Set on the first settled
     * event, not on registration — a brand that registered and never funded
     * anything has not been a sponsor since anything.
     */
    @Column(name = "sponsor_since")
    val sponsorSince: Date? = null,

    @Column(name = "closed_at")
    val closedAt: Date? = null,
) : AbstractEntity() {
    /**
     * Whether the category needs a human before this brand is carried. Derived
     * rather than stored: the design's board 1 draws `restricted` as a field,
     * but a stored copy of [SponsorCategory.policy] is a second truth that goes
     * stale the day the policy table changes.
     */
    val isCategoryRestricted: Boolean
        get() = category.policy != SponsorCategoryPolicy.ALLOWED

    /** Whether this brand may fund anything at all, category and status agreeing. */
    val canSpend: Boolean
        get() = status.canSpend && category.policy != SponsorCategoryPolicy.BLOCKED
}

/**
 * Written by hand because [Sponsor] is not a data class. Every call site must
 * pass what it changes and nothing else; a parameter forgotten here nulls a
 * column on every save.
 */
fun Sponsor.copy(
    name: String = this.name,
    legalName: String? = this.legalName,
    about: String? = this.about,
    category: SponsorCategory = this.category,
    status: SponsorStatus = this.status,
    logoUrl: String? = this.logoUrl,
    accent: String? = this.accent,
    website: String? = this.website,
    headquarters: String? = this.headquarters,
    perkCode: String? = this.perkCode,
    perkDescription: String? = this.perkDescription,
    perkValidUntil: Date? = this.perkValidUntil,
    verifiedAt: Date? = this.verifiedAt,
    sponsorSince: Date? = this.sponsorSince,
    closedAt: Date? = this.closedAt,
): Sponsor = Sponsor(
    id = this.id,
    slug = this.slug,
    name = name,
    legalName = legalName,
    about = about,
    category = category,
    status = status,
    logoUrl = logoUrl,
    accent = accent,
    website = website,
    headquarters = headquarters,
    perkCode = perkCode,
    perkDescription = perkDescription,
    perkValidUntil = perkValidUntil,
    verifiedAt = verifiedAt,
    sponsorSince = sponsorSince,
    closedAt = closedAt,
).apply {
    this.createdAt = this@copy.createdAt
    this.updatedAt = this@copy.updatedAt
}
