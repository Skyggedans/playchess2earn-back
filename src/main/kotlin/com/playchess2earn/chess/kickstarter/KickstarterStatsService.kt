package com.playchess2earn.chess.kickstarter

import com.playchess2earn.chess.kickstarter.dto.InfluencerFunnelDto
import com.playchess2earn.chess.kickstarter.dto.TagFunnelDto
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * The referral funnel so far (EG-874): clicks and confirmed launch sign-ups,
 * per tag and summed per influencer — one creator's `-yt`, `-tt` and base tags
 * are one row with its tags beneath. Pledges join it once the Kickstarter
 * report is imported (EG-875). The site's own tags come as the row with no
 * influencer.
 */
@Service
class KickstarterStatsService(
    private val tags: KickstarterRefTagRepository,
    private val clicks: RefClickRepository,
    private val subscriptions: LaunchSubscriptionRepository,
) {
    @Transactional(readOnly = true)
    fun byInfluencer(): List<InfluencerFunnelDto> {
        val clicksByTag = clicks.countGroupedByTag().associate { it.tag to it.count }
        val subscriptionsByTag = subscriptions.countConfirmedGroupedByTag().associate { it.tag to it.count }

        return tags
            .findAll()
            .groupBy { it.influencerId }
            .map { (influencerId, owned) ->
                val rows =
                    owned
                        .sortedBy { it.tag }
                        .map {
                            TagFunnelDto(
                                tag = it.tag,
                                platform = it.platform,
                                clicks = clicksByTag[it.tag] ?: 0,
                                subscriptions = subscriptionsByTag[it.tag] ?: 0,
                            )
                        }

                InfluencerFunnelDto(
                    influencerId = influencerId,
                    clicks = rows.sumOf { it.clicks },
                    subscriptions = rows.sumOf { it.subscriptions },
                    tags = rows,
                )
            }.sortedByDescending { it.clicks }
    }
}
