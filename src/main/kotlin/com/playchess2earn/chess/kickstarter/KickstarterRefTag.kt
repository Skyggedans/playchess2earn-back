package com.playchess2earn.chess.kickstarter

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
import org.springframework.data.jpa.repository.JpaRepository

/**
 * A referral tag of the Kickstarter campaign (EG-874): the `ref` a creator's
 * link carries, at `/r/{tag}` and on the campaign URL.
 *
 * One influencer holds several — a base tag and one per platform
 * (`chessqueen`, `chessqueen-yt`, …) — so the funnel can tell which channel
 * worked while the payout still sums by influencer. [influencerId] is null for
 * the site's own tags (`site`). No FK: a tag outlives nothing it points at, and
 * a click is logged against the tag text before anything is joined.
 */
@Entity
@Table(
    name = "kickstarter_ref_tags",
    uniqueConstraints = [UniqueConstraint(name = "uq_kickstarter_ref_tags_tag", columnNames = ["tag"])],
    indexes = [
        Index(name = "idx_kickstarter_ref_tags_influencer", columnList = "influencer_id"),
        Index(name = "idx_kickstarter_ref_tags_user", columnList = "user_id"),
    ],
)
class KickstarterRefTag(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null,
    /** Lowercase letters, digits and single hyphens — see [RefTagSlug]. */
    @Column(nullable = false, length = 64)
    val tag: String,
    @Column(name = "influencer_id")
    val influencerId: Long? = null,
    @Column(length = 16)
    @Enumerated(EnumType.STRING)
    val platform: RefTagPlatform? = null,
    /** The account whose Share button this tag is (EG-876); null for a creator's or the site's. */
    @Column(name = "user_id")
    val userId: Long? = null,
) : AbstractEntity()

/** Where a creator publishes; the suffix is what the platform's tag ends in. */
enum class RefTagPlatform(
    val suffix: String,
) {
    YOUTUBE("yt"),
    TIKTOK("tt"),
    INSTAGRAM("ig"),
    X("x"),
    TELEGRAM("tg"),
}

interface KickstarterRefTagRepository : JpaRepository<KickstarterRefTag, Long> {
    fun existsByTag(tag: String): Boolean

    fun findByTag(tag: String): KickstarterRefTag?

    fun findAllByInfluencerId(influencerId: Long): List<KickstarterRefTag>

    fun findByUserId(userId: Long): KickstarterRefTag?
}

/** A count per tag, as the aggregate queries return it. */
data class TagCount(
    val tag: String,
    val count: Long,
)
