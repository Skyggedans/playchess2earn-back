package com.playchess2earn.chess.kickstarter.dto

import com.fasterxml.jackson.annotation.JsonProperty
import com.playchess2earn.chess.kickstarter.KickstarterContent
import jakarta.validation.constraints.Email
import jakarta.validation.constraints.PositiveOrZero
import jakarta.validation.constraints.Size

data class KickstarterFaqDto(
    @param:JsonProperty("question")
    val question: String,
    @param:JsonProperty("answer")
    val answer: String,
)

/** A reward tier as the landing previews it; an unknown price or date reads `[TBD]`. */
data class KickstarterTierDto(
    @param:JsonProperty("name")
    val name: String,
    @param:JsonProperty("description")
    val description: String,
    @param:JsonProperty("price")
    val price: String,
    @param:JsonProperty("delivery")
    val delivery: String,
)

data class KickstarterPollDto(
    @param:JsonProperty("question")
    val question: String,
    @param:JsonProperty("options")
    val options: List<String>,
    @param:JsonProperty("counts")
    val counts: List<Int>,
    @param:JsonProperty("isOpen")
    val isOpen: Boolean,
    /** The signed-in viewer's own vote, when they have cast one. */
    @param:JsonProperty("myChoice")
    val myChoice: Int?,
)

/** The landing in one read (EG-876). [subscriberCount] is null while the admin hides it. */
data class KickstarterLandingDto(
    @param:JsonProperty("campaign")
    val campaign: KickstarterCampaignDto,
    @param:JsonProperty("subscriberCount")
    val subscriberCount: Long?,
    @param:JsonProperty("faq")
    val faq: List<KickstarterFaqDto>,
    @param:JsonProperty("tiers")
    val tiers: List<KickstarterTierDto>,
    @param:JsonProperty("poll")
    val poll: KickstarterPollDto?,
)

/** The landing's editable text, as the admin writes it. */
data class KickstarterContentDto(
    @param:JsonProperty("faqText")
    @field:Size(max = 20_000, message = "length")
    val faqText: String? = null,
    @param:JsonProperty("tiersText")
    @field:Size(max = 10_000, message = "length")
    val tiersText: String? = null,
    @param:JsonProperty("pollQuestion")
    @field:Size(max = 300, message = "length")
    val pollQuestion: String? = null,
    @param:JsonProperty("pollOptionsText")
    @field:Size(max = 2_000, message = "length")
    val pollOptionsText: String? = null,
    @param:JsonProperty("isPollOpen")
    val isPollOpen: Boolean = false,
)

fun KickstarterContent.toDto(): KickstarterContentDto =
    KickstarterContentDto(
        faqText = faqText,
        tiersText = tiersText,
        pollQuestion = pollQuestion,
        pollOptionsText = pollOptionsText,
        isPollOpen = isPollOpen,
    )

/** The body of `POST /kickstarter/poll/vote`; [email] only for a guest. */
data class KickstarterVoteDto(
    @param:JsonProperty("optionIndex")
    @field:PositiveOrZero
    val optionIndex: Int,
    @param:JsonProperty("email")
    @field:Email(message = "email")
    @field:Size(max = 254, message = "length")
    val email: String? = null,
)

data class KickstarterShareLinkDto(
    @param:JsonProperty("tag")
    val tag: String,
    @param:JsonProperty("url")
    val url: String,
)
