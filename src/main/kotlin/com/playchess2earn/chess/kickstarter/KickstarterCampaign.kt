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
) : AbstractEntity() {
    companion object {
        const val SINGLETON_ID = 1L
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
            ),
        )
}
