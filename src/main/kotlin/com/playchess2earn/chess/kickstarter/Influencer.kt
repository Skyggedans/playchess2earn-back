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
import jakarta.persistence.Temporal
import jakarta.persistence.TemporalType
import jakarta.persistence.UniqueConstraint
import org.springframework.data.jpa.repository.JpaRepository
import java.time.LocalDate
import java.util.Date

/**
 * A creator in the Kickstarter partner program (EG-874, EG-875). Their tags are
 * [KickstarterRefTag] rows pointing back here.
 *
 * Nothing a payout needs is stored: bank details and documents are asked for
 * later, outside this table, and only from creators who are owed money. The
 * three agreements are kept as the moment each was given.
 */
@Entity
@Table(
    name = "kickstarter_influencers",
    uniqueConstraints = [UniqueConstraint(name = "uq_kickstarter_influencers_email", columnNames = ["email"])],
    indexes = [Index(name = "idx_kickstarter_influencers_token", columnList = "confirm_token_hash")],
)
class Influencer(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null,
    @Column(nullable = false, length = 60)
    val nickname: String,
    /** Trimmed and lowercased. */
    @Column(nullable = false, length = 254)
    val email: String,
    @Column(nullable = false, length = 16)
    @Enumerated(EnumType.STRING)
    val status: InfluencerStatus = InfluencerStatus.PENDING,
    @Column(name = "display_name", length = 120)
    val displayName: String? = null,
    /** ISO 3166-1 alpha-2, uppercase. */
    @Column(length = 2)
    val country: String? = null,
    @Column(name = "content_language", length = 32)
    val contentLanguage: String? = null,
    @Column(length = 2000)
    val comment: String? = null,
    @Column(name = "confirm_token_hash", length = 64)
    val confirmTokenHash: String? = null,
    @Temporal(TemporalType.TIMESTAMP)
    @Column(name = "email_confirmed_at")
    val emailConfirmedAt: Date? = null,
    @Temporal(TemporalType.TIMESTAMP)
    @Column(name = "agreed_at")
    val agreedAt: Date? = null,
    @Temporal(TemporalType.TIMESTAMP)
    @Column(name = "reviewed_at")
    val reviewedAt: Date? = null,
) : AbstractEntity()

fun Influencer.copy(
    status: InfluencerStatus = this.status,
    confirmTokenHash: String? = this.confirmTokenHash,
    emailConfirmedAt: Date? = this.emailConfirmedAt,
    reviewedAt: Date? = this.reviewedAt,
): Influencer =
    Influencer(
        id = this.id,
        nickname = this.nickname,
        email = this.email,
        status = status,
        displayName = this.displayName,
        country = this.country,
        contentLanguage = this.contentLanguage,
        comment = this.comment,
        confirmTokenHash = confirmTokenHash,
        emailConfirmedAt = emailConfirmedAt,
        agreedAt = this.agreedAt,
        reviewedAt = reviewedAt,
    ).apply {
        createdAt = this@copy.createdAt
    }

/**
 * Where a creator publishes, as the application form offers it. Five of them
 * get a tag of their own ([refTagPlatform]); a Twitch or other channel shares
 * the creator's base tag.
 */
enum class CreatorPlatform(
    val refTagPlatform: RefTagPlatform?,
) {
    YOUTUBE(RefTagPlatform.YOUTUBE),
    TIKTOK(RefTagPlatform.TIKTOK),
    INSTAGRAM(RefTagPlatform.INSTAGRAM),
    X(RefTagPlatform.X),
    TELEGRAM(RefTagPlatform.TELEGRAM),
    TWITCH(null),
    OTHER(null),
}

enum class InfluencerStatus {
    PENDING,
    APPROVED,
    REJECTED,
}

interface InfluencerRepository : JpaRepository<Influencer, Long> {
    fun findByEmail(email: String): Influencer?

    fun findByConfirmTokenHash(confirmTokenHash: String): Influencer?

    fun findAllByOrderByCreatedAtDescIdDesc(): List<Influencer>
}

/** One channel listed on an application. */
@Entity
@Table(
    name = "kickstarter_influencer_platforms",
    indexes = [Index(name = "idx_kickstarter_influencer_platforms_influencer", columnList = "influencer_id")],
)
class InfluencerPlatform(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null,
    @Column(name = "influencer_id", nullable = false)
    val influencerId: Long,
    @Column(nullable = false, length = 16)
    @Enumerated(EnumType.STRING)
    val platform: CreatorPlatform,
    @Column(nullable = false, length = 500)
    val url: String,
    @Column
    val audience: Long? = null,
) : AbstractEntity()

interface InfluencerPlatformRepository : JpaRepository<InfluencerPlatform, Long> {
    fun findAllByInfluencerId(influencerId: Long): List<InfluencerPlatform>
}

/**
 * A post a creator says they published. Only a [verified] one counts: a
 * creator joins the pool once the admin has seen at least one.
 */
@Entity
@Table(
    name = "kickstarter_publications",
    indexes = [Index(name = "idx_kickstarter_publications_influencer", columnList = "influencer_id")],
)
class InfluencerPublication(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null,
    @Column(name = "influencer_id", nullable = false)
    val influencerId: Long,
    @Column(nullable = false, length = 500)
    val url: String,
    @Column(nullable = false, length = 16)
    @Enumerated(EnumType.STRING)
    val platform: CreatorPlatform,
    @Column(name = "published_on", nullable = false)
    val publishedOn: LocalDate,
    @Column(nullable = false)
    val verified: Boolean = false,
) : AbstractEntity()

fun InfluencerPublication.copy(verified: Boolean = this.verified): InfluencerPublication =
    InfluencerPublication(
        id = this.id,
        influencerId = this.influencerId,
        url = this.url,
        platform = this.platform,
        publishedOn = this.publishedOn,
        verified = verified,
    ).apply {
        createdAt = this@copy.createdAt
    }

interface InfluencerPublicationRepository : JpaRepository<InfluencerPublication, Long> {
    fun findAllByInfluencerIdOrderByPublishedOnDesc(influencerId: Long): List<InfluencerPublication>

    fun findAllByVerifiedTrue(): List<InfluencerPublication>
}
