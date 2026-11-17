package com.playchess2earn.chess.user.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty

/**
 * The brand a player acts for, on their public profile (EG-756) — what the
 * profile's sponsor card draws: the wordmark with its logo and accent, the
 * verified mark, and the slug its "Page" link opens `/sponsor/{slug}` on.
 *
 * Only ever a brand whose page is public, so [verified] false means
 * RESTRICTED: approved once, spending suspended, page still up.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
data class UserSponsorDto(
    @param:JsonProperty("id")
    val id: Long,
    @param:JsonProperty("slug")
    val slug: String,
    @param:JsonProperty("name")
    val name: String,
    @param:JsonProperty("logoUrl")
    val logoUrl: String? = null,
    @param:JsonProperty("accent")
    val accent: String? = null,
    @param:JsonProperty("verified")
    val verified: Boolean,
)
