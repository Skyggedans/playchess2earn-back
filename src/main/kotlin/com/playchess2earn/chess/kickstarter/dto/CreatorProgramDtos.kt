package com.playchess2earn.chess.kickstarter.dto

import com.fasterxml.jackson.annotation.JsonProperty
import com.playchess2earn.chess.kickstarter.CreatorActivityFlag
import com.playchess2earn.chess.kickstarter.CreatorPlatform
import com.playchess2earn.chess.kickstarter.CreatorPoolResult
import com.playchess2earn.chess.kickstarter.Influencer
import com.playchess2earn.chess.kickstarter.InfluencerPlatform
import com.playchess2earn.chess.kickstarter.InfluencerPublication
import com.playchess2earn.chess.kickstarter.InfluencerStatus
import com.playchess2earn.chess.kickstarter.KickstarterPayout
import com.playchess2earn.chess.kickstarter.KickstarterPayoutStatus
import com.playchess2earn.chess.kickstarter.TagResult
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.PositiveOrZero
import jakarta.validation.constraints.Size
import java.time.LocalDate

/** A post a creator added, as the dashboard and the admin list it (EG-875). */
data class CreatorPublicationDto(
    @param:JsonProperty("id")
    val id: Long,
    @param:JsonProperty("url")
    val url: String,
    @param:JsonProperty("platform")
    val platform: CreatorPlatform,
    /** ISO date — there is no jsr310 module, so never a `LocalDate` on the wire. */
    @param:JsonProperty("publishedOn")
    val publishedOn: String,
    @param:JsonProperty("verified")
    val verified: Boolean,
)

fun InfluencerPublication.toDto(): CreatorPublicationDto =
    CreatorPublicationDto(
        id = id!!,
        url = url,
        platform = platform,
        publishedOn = publishedOn.toString(),
        verified = verified,
    )

/** The body of `POST /kickstarter/creators/me/publications`. */
data class NewPublicationDto(
    @param:JsonProperty("url")
    @field:NotBlank(message = "required")
    @field:Size(max = 500, message = "length")
    @field:Pattern(regexp = "^https?://\\S+$", message = "url")
    val url: String,
    @param:JsonProperty("platform")
    @field:NotNull
    val platform: CreatorPlatform,
    @param:JsonProperty("publishedOn")
    @field:NotBlank(message = "required")
    @field:Pattern(regexp = "^\\d{4}-\\d{2}-\\d{2}$", message = "date")
    val publishedOnText: String,
) {
    fun publishedOnDate(): LocalDate = LocalDate.parse(publishedOnText)
}

/** A creator's own dashboard (EG-875). Money in cents; null share before there is one. */
data class CreatorDashboardDto(
    @param:JsonProperty("status")
    val status: InfluencerStatus,
    @param:JsonProperty("isEmailConfirmed")
    val isEmailConfirmed: Boolean,
    @param:JsonProperty("links")
    val links: List<String>,
    @param:JsonProperty("clicks")
    val clicks: Long,
    @param:JsonProperty("subscriptions")
    val subscriptions: Long,
    @param:JsonProperty("pledges")
    val pledges: Int,
    @param:JsonProperty("pledgedCents")
    val pledgedCents: Long,
    @param:JsonProperty("estimatedShareCents")
    val estimatedShareCents: Long?,
    @param:JsonProperty("publications")
    val publications: List<CreatorPublicationDto>,
)

data class CreatorPlatformRowDto(
    @param:JsonProperty("platform")
    val platform: CreatorPlatform,
    @param:JsonProperty("url")
    val url: String,
    @param:JsonProperty("audience")
    val audience: Long?,
)

/** An application as the admin reviews it. */
data class AdminInfluencerDto(
    @param:JsonProperty("id")
    val id: Long,
    @param:JsonProperty("nickname")
    val nickname: String,
    @param:JsonProperty("displayName")
    val displayName: String?,
    @param:JsonProperty("email")
    val email: String,
    @param:JsonProperty("country")
    val country: String?,
    @param:JsonProperty("contentLanguage")
    val contentLanguage: String?,
    @param:JsonProperty("comment")
    val comment: String?,
    @param:JsonProperty("status")
    val status: InfluencerStatus,
    @param:JsonProperty("isEmailConfirmed")
    val isEmailConfirmed: Boolean,
    @param:JsonProperty("appliedAt")
    val appliedAt: Long?,
    @param:JsonProperty("platforms")
    val platforms: List<CreatorPlatformRowDto>,
    @param:JsonProperty("tags")
    val tags: List<String>,
    @param:JsonProperty("publications")
    val publications: List<CreatorPublicationDto>,
)

fun Influencer.toDto(
    platforms: List<InfluencerPlatform>,
    tags: List<String>,
    publications: List<CreatorPublicationDto>,
): AdminInfluencerDto =
    AdminInfluencerDto(
        id = id!!,
        nickname = nickname,
        displayName = displayName,
        email = email,
        country = country,
        contentLanguage = contentLanguage,
        comment = comment,
        status = status,
        isEmailConfirmed = emailConfirmedAt != null,
        appliedAt = createdAt?.time,
        platforms = platforms.map { CreatorPlatformRowDto(it.platform, it.url, it.audience) },
        tags = tags,
        publications = publications,
    )

/** One tag's Kickstarter result, typed in or imported. */
data class TagResultDto(
    @param:JsonProperty("tag")
    @field:NotBlank(message = "required")
    @field:Size(max = 64, message = "length")
    val tag: String,
    @param:JsonProperty("pledges")
    @field:PositiveOrZero
    val pledges: Int,
    @param:JsonProperty("amountCents")
    @field:PositiveOrZero
    val amountCents: Long,
    @param:JsonProperty("droppedPledges")
    @field:PositiveOrZero
    val droppedPledges: Int = 0,
    @param:JsonProperty("droppedCents")
    @field:PositiveOrZero
    val droppedCents: Long = 0,
    @param:JsonProperty("minTierPledges")
    @field:PositiveOrZero
    val minTierPledges: Int = 0,
    @param:JsonProperty("minTierCents")
    @field:PositiveOrZero
    val minTierCents: Long = 0,
) {
    fun toResult(): TagResult =
        TagResult(
            tag = tag.trim().lowercase(),
            pledges = pledges,
            amountCents = amountCents,
            droppedCents = droppedCents,
            minTierCents = minTierCents,
            droppedPledges = droppedPledges,
            minTierPledges = minTierPledges,
        )
}

fun TagResult.toDto(): TagResultDto =
    TagResultDto(
        tag = tag,
        pledges = pledges,
        amountCents = amountCents,
        droppedPledges = droppedPledges,
        droppedCents = droppedCents,
        minTierPledges = minTierPledges,
        minTierCents = minTierCents,
    )

/** One creator in the admin's funnel: clicks → sign-ups → pledges → amount, and flags. */
data class AdminFunnelRowDto(
    @param:JsonProperty("influencerId")
    val influencerId: Long?,
    @param:JsonProperty("nickname")
    val nickname: String?,
    @param:JsonProperty("status")
    val status: InfluencerStatus?,
    @param:JsonProperty("clicks")
    val clicks: Long,
    @param:JsonProperty("subscriptions")
    val subscriptions: Long,
    @param:JsonProperty("pledges")
    val pledges: Int,
    @param:JsonProperty("pledgedCents")
    val pledgedCents: Long,
    @param:JsonProperty("clickToPledgePercent")
    val clickToPledgePercent: Double?,
    @param:JsonProperty("flags")
    val flags: Set<CreatorActivityFlag>,
    @param:JsonProperty("tags")
    val tags: List<TagFunnelDto>,
)

data class CreatorShareDto(
    @param:JsonProperty("influencerId")
    val influencerId: Long,
    @param:JsonProperty("nickname")
    val nickname: String?,
    @param:JsonProperty("basisCents")
    val basisCents: Long,
    @param:JsonProperty("shareCents")
    val shareCents: Long,
    @param:JsonProperty("isEligible")
    val isEligible: Boolean,
    @param:JsonProperty("isBelowThreshold")
    val isBelowThreshold: Boolean,
)

/** The pool on today's data, with the cents rounding and the threshold left over. */
data class CreatorPoolDto(
    @param:JsonProperty("poolCents")
    val poolCents: Long,
    @param:JsonProperty("totalBasisCents")
    val totalBasisCents: Long,
    @param:JsonProperty("remainderCents")
    val remainderCents: Long,
    @param:JsonProperty("shares")
    val shares: List<CreatorShareDto>,
)

fun CreatorPoolResult.toDto(nicknames: Map<Long, String>): CreatorPoolDto =
    CreatorPoolDto(
        poolCents = poolCents,
        totalBasisCents = totalBasisCents,
        remainderCents = remainderCents,
        shares =
            shares.sortedByDescending { it.shareCents }.map {
                CreatorShareDto(
                    influencerId = it.influencerId,
                    nickname = nicknames[it.influencerId],
                    basisCents = it.basisCents,
                    shareCents = it.shareCents,
                    isEligible = it.isEligible,
                    isBelowThreshold = it.isBelowThreshold,
                )
            },
    )

data class KickstarterPayoutDto(
    @param:JsonProperty("id")
    val id: Long,
    @param:JsonProperty("influencerId")
    val influencerId: Long,
    @param:JsonProperty("nickname")
    val nickname: String?,
    @param:JsonProperty("amountCents")
    val amountCents: Long,
    @param:JsonProperty("status")
    val status: KickstarterPayoutStatus,
    @param:JsonProperty("paidOn")
    val paidOn: String?,
    @param:JsonProperty("method")
    val method: String?,
    @param:JsonProperty("comment")
    val comment: String?,
)

fun KickstarterPayout.toDto(nickname: String?): KickstarterPayoutDto =
    KickstarterPayoutDto(
        id = id!!,
        influencerId = influencerId,
        nickname = nickname,
        amountCents = amountCents,
        status = status,
        paidOn = paidOn?.toString(),
        method = method,
        comment = comment,
    )

/** The body of `PUT /admin/kickstarter/payouts/{id}`. */
data class PayoutUpdateDto(
    @param:JsonProperty("status")
    @field:NotNull
    val status: KickstarterPayoutStatus,
    @param:JsonProperty("paidOn")
    @field:Pattern(regexp = "^\\d{4}-\\d{2}-\\d{2}$", message = "date")
    val paidOnText: String? = null,
    @param:JsonProperty("method")
    @field:Size(max = 60, message = "length")
    val method: String? = null,
    @param:JsonProperty("comment")
    @field:Size(max = 500, message = "length")
    val comment: String? = null,
) {
    fun paidOnDate(): LocalDate? = paidOnText?.let(LocalDate::parse)
}
