package com.playchess2earn.chess.kickstarter

import com.playchess2earn.chess.kickstarter.dto.KickstarterCampaignDto
import com.playchess2earn.chess.shared.persistence.AbstractEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * The campaign as the site knows it (EG-874): one row, id 1, edited in the
 * admin. Kickstarter has no API to read a campaign's figures from, so the
 * status, the URL and the totals are typed in by hand; nothing about the
 * campaign lives in code or configuration.
 */
@Entity
@Table(name = "kickstarter_campaign")
class KickstarterCampaign(
    @Id
    val id: Long = SINGLETON_ID,
    @Column(nullable = false, length = 16)
    @Enumerated(EnumType.STRING)
    val status: KickstarterCampaignStatus = KickstarterCampaignStatus.PRELAUNCH,
    @Column(name = "kickstarter_url", length = 500)
    val kickstarterUrl: String? = null,
    @Column(name = "goal_cents")
    val goalCents: Long? = null,
    @Column(name = "pledged_cents")
    val pledgedCents: Long? = null,
    @Column(name = "backers_count")
    val backersCount: Int? = null,
    /**
     * What Kickstarter actually collected once the campaign closed, after
     * pledges that failed to collect — the creator pool's base (EG-875).
     */
    @Column(name = "collected_cents")
    val collectedCents: Long? = null,
    /** The creator pool as basis points of [collectedCents]: 200 is 2%. */
    @Column(name = "pool_basis_points", nullable = false)
    val poolBasisPoints: Int = DEFAULT_POOL_BASIS_POINTS,
    @Column(name = "payout_threshold_cents", nullable = false)
    val payoutThresholdCents: Long = 0,
    /** Whether pledges at the cheapest reward tier stay out of the pool's split. */
    @Column(name = "exclude_minimum_tier", nullable = false)
    val excludeMinimumTier: Boolean = false,
    /** Whether the landing shows how many have asked to be told at launch (EG-876). */
    @Column(name = "show_subscriber_count", nullable = false)
    val showSubscriberCount: Boolean = false,
    /** The count stays hidden below this, so a small number never reads as a weak one. */
    @Column(name = "subscriber_count_threshold", nullable = false)
    val subscriberCountThreshold: Long = 0,
    /** Whether the landing embeds Kickstarter's own project widget once the campaign is live. */
    @Column(name = "embed_enabled", nullable = false)
    val isEmbedEnabled: Boolean = false,
) : AbstractEntity() {
    companion object {
        const val SINGLETON_ID = 1L
        const val DEFAULT_POOL_BASIS_POINTS = 200
    }
}

enum class KickstarterCampaignStatus {
    PRELAUNCH,
    LIVE,
    FUNDED,
    ENDED,
    ;

    /** Whether outgoing links go to Kickstarter rather than to our landing. */
    val isOnKickstarter: Boolean get() = this != PRELAUNCH

    /** Funded is the one status the creator pool pays out in. */
    val isSuccessful: Boolean get() = this == FUNDED
}

interface KickstarterCampaignRepository : JpaRepository<KickstarterCampaign, Long>

@Service
class KickstarterCampaignService(
    private val campaigns: KickstarterCampaignRepository,
) {
    /** The campaign, or a pre-launch one with nothing set before the admin first saves it. */
    @Transactional(readOnly = true)
    fun current(): KickstarterCampaign = campaigns.findById(KickstarterCampaign.SINGLETON_ID).orElse(null) ?: KickstarterCampaign()

    @Transactional
    fun update(dto: KickstarterCampaignDto): KickstarterCampaign =
        campaigns.save(
            KickstarterCampaign(
                status = dto.status,
                kickstarterUrl = dto.kickstarterUrl?.trim()?.ifEmpty { null },
                goalCents = dto.goalCents,
                pledgedCents = dto.pledgedCents,
                backersCount = dto.backersCount,
                collectedCents = dto.collectedCents,
                poolBasisPoints = dto.poolBasisPoints ?: KickstarterCampaign.DEFAULT_POOL_BASIS_POINTS,
                payoutThresholdCents = dto.payoutThresholdCents ?: 0,
                excludeMinimumTier = dto.excludeMinimumTier ?: false,
                showSubscriberCount = dto.showSubscriberCount ?: false,
                subscriberCountThreshold = dto.subscriberCountThreshold ?: 0,
                isEmbedEnabled = dto.isEmbedEnabled ?: false,
            ),
        )
}
