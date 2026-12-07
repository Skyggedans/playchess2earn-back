package com.playchess2earn.chess.kickstarter.dto

import com.fasterxml.jackson.annotation.JsonProperty
import com.playchess2earn.chess.kickstarter.CreatorPlatform
import com.playchess2earn.chess.kickstarter.KickstarterCampaign
import com.playchess2earn.chess.kickstarter.KickstarterCampaignStatus
import com.playchess2earn.chess.kickstarter.RefTagPlatform
import jakarta.validation.Valid
import jakarta.validation.constraints.AssertTrue
import jakarta.validation.constraints.Email
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Pattern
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
    @param:JsonProperty("collectedCents")
    @field:PositiveOrZero
    val collectedCents: Long? = null,
    @param:JsonProperty("poolBasisPoints")
    @field:PositiveOrZero
    @field:Max(10_000)
    val poolBasisPoints: Int? = null,
    @param:JsonProperty("payoutThresholdCents")
    @field:PositiveOrZero
    val payoutThresholdCents: Long? = null,
    @param:JsonProperty("excludeMinimumTier")
    val excludeMinimumTier: Boolean? = null,
    @param:JsonProperty("showSubscriberCount")
    val showSubscriberCount: Boolean? = null,
    @param:JsonProperty("subscriberCountThreshold")
    @field:PositiveOrZero
    val subscriberCountThreshold: Long? = null,
    @param:JsonProperty("isEmbedEnabled")
    val isEmbedEnabled: Boolean? = null,
)

fun KickstarterCampaign.toDto(): KickstarterCampaignDto =
    KickstarterCampaignDto(
        status = status,
        kickstarterUrl = kickstarterUrl,
        goalCents = goalCents,
        pledgedCents = pledgedCents,
        backersCount = backersCount,
        collectedCents = collectedCents,
        poolBasisPoints = poolBasisPoints,
        payoutThresholdCents = payoutThresholdCents,
        excludeMinimumTier = excludeMinimumTier,
        showSubscriberCount = showSubscriberCount,
        subscriberCountThreshold = subscriberCountThreshold,
        isEmbedEnabled = isEmbedEnabled,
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

/** One channel a creator publishes on, as the application lists it (EG-875). */
data class CreatorPlatformDto(
    @param:JsonProperty("platform")
    @field:NotNull
    val platform: CreatorPlatform,
    @param:JsonProperty("url")
    @field:NotBlank(message = "required")
    @field:Size(max = 500, message = "length")
    @field:Pattern(regexp = "^https?://\\S+$", message = "url")
    val url: String,
    @param:JsonProperty("audience")
    @field:PositiveOrZero
    val audience: Long? = null,
)

/**
 * The body of `POST /kickstarter/creators` (EG-875). It asks for nothing a
 * payout needs: bank details and documents are requested later, and only from
 * creators who are owed one. [website] is a honeypot the form hides.
 */
data class CreatorApplicationDto(
    @param:JsonProperty("displayName")
    @field:NotBlank(message = "required")
    @field:Size(max = 120, message = "length")
    val displayName: String,
    @param:JsonProperty("nickname")
    @field:NotBlank(message = "required")
    @field:Size(max = 60, message = "length")
    val nickname: String,
    @param:JsonProperty("email")
    @field:NotBlank(message = "required")
    @field:Email(message = "email")
    @field:Size(max = 254, message = "length")
    val email: String,
    @param:JsonProperty("country")
    @field:Pattern(regexp = "^[A-Za-z]{2}$", message = "country")
    val country: String,
    @param:JsonProperty("platforms")
    @field:Size(min = 1, max = 8, message = "platforms")
    @field:Valid
    val platforms: List<CreatorPlatformDto>,
    @param:JsonProperty("contentLanguage")
    @field:NotBlank(message = "required")
    @field:Size(max = 32, message = "length")
    val contentLanguage: String,
    @param:JsonProperty("comment")
    @field:Size(max = 2000, message = "length")
    val comment: String? = null,
    @param:JsonProperty("hasAcceptedTerms")
    @field:AssertTrue(message = "required")
    val hasAcceptedTerms: Boolean,
    @param:JsonProperty("hasAcceptedDataProcessing")
    @field:AssertTrue(message = "required")
    val hasAcceptedDataProcessing: Boolean,
    @param:JsonProperty("hasPledgedAdDisclosure")
    @field:AssertTrue(message = "required")
    val hasPledgedAdDisclosure: Boolean,
    @param:JsonProperty("website")
    val website: String? = null,
)
