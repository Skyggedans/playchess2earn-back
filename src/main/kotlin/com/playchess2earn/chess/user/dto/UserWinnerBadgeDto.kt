package com.playchess2earn.chess.user.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty

/**
 * One winner badge on a player's public profile (EG-763) — the pill the
 * mockup draws under the nickname, "NORDWING Champion '26": the brand with
 * its logo and accent, the slug the badge links `/sponsor/{slug}` on, the
 * place the player took, and when the event ended, in epoch milliseconds.
 *
 * Names no event: the brand's events may be private, and the badge is the
 * brand's mark on the player, not a link into the event.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
data class UserWinnerBadgeDto(
    @param:JsonProperty("sponsorId")
    val sponsorId: Long,
    @param:JsonProperty("sponsorSlug")
    val sponsorSlug: String,
    @param:JsonProperty("sponsorName")
    val sponsorName: String,
    @param:JsonProperty("logoUrl")
    val logoUrl: String? = null,
    @param:JsonProperty("accent")
    val accent: String? = null,
    @param:JsonProperty("place")
    val place: Int,
    @param:JsonProperty("wonAt")
    val wonAt: Long,
)
