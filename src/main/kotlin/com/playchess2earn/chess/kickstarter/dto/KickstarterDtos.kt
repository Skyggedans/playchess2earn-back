package com.playchess2earn.chess.kickstarter.dto

import com.fasterxml.jackson.annotation.JsonProperty
import com.playchess2earn.chess.kickstarter.KickstarterCampaign
import com.playchess2earn.chess.kickstarter.KickstarterCampaignStatus
import com.playchess2earn.chess.kickstarter.RefTagPlatform
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.PositiveOrZero
import jakarta.validation.constraints.Size

/** The campaign as the admin edits it and the landing reads it (EG-874). */
data class KickstarterCampaignDto(
    @param:JsonProperty("status")
    @field:NotNull
    val status: KickstarterCampaignStatus,
    @param:JsonProperty("kickstarterUrl")
    @field:Size(max = 500, message = "length")
    val kickstarterUrl: String? = null,
    @param:JsonProperty("goalCents")
    @field:PositiveOrZero
    val goalCents: Long? = null,
    @param:JsonProperty("pledgedCents")
    @field:PositiveOrZero
    val pledgedCents: Long? = null,
    @param:JsonProperty("backersCount")
    @field:PositiveOrZero
    val backersCount: Int? = null,
)

fun KickstarterCampaign.toDto(): KickstarterCampaignDto =
    KickstarterCampaignDto(
        status = status,
        kickstarterUrl = kickstarterUrl,
        goalCents = goalCents,
        pledgedCents = pledgedCents,
        backersCount = backersCount,
    )

data class TagFunnelDto(
    @param:JsonProperty("tag")
    val tag: String,
    @param:JsonProperty("platform")
    val platform: RefTagPlatform?,
    @param:JsonProperty("clicks")
    val clicks: Long,
    @param:JsonProperty("subscriptions")
    val subscriptions: Long,
)

/** One influencer's tags summed; [influencerId] null is the site's own tags. */
data class InfluencerFunnelDto(
    @param:JsonProperty("influencerId")
    val influencerId: Long?,
    @param:JsonProperty("clicks")
    val clicks: Long,
    @param:JsonProperty("subscriptions")
    val subscriptions: Long,
    @param:JsonProperty("tags")
    val tags: List<TagFunnelDto>,
)
