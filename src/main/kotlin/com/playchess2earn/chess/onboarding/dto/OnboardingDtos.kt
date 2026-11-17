package com.playchess2earn.chess.onboarding.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import com.playchess2earn.chess.onboarding.StrengthLevel

/**
 * A linked external account as shown to the client: the raw external per-speed
 * ratings for the profile badge, plus the server-computed seed preview
 * ("blitz 1742 -> you'll start at 1700"). Never carries an access token.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
data class LinkedAccountDto(
    @param:JsonProperty("platform")
    val platform: String,
    @param:JsonProperty("username")
    val username: String,
    @param:JsonProperty("verified")
    val verified: Boolean,
    @param:JsonProperty("bullet")
    val bullet: Int? = null,
    @param:JsonProperty("blitz")
    val blitz: Int? = null,
    @param:JsonProperty("rapid")
    val rapid: Int? = null,
    @param:JsonProperty("classical")
    val classical: Int? = null,
    /** In-app rating the player would start at (the primary/headline seed). */
    @param:JsonProperty("seedPreview")
    val seedPreview: Int? = null,
    /** Which external speed drove the primary seed (e.g. "BLITZ"). */
    @param:JsonProperty("seedSpeed")
    val seedSpeed: String? = null,
)

data class LichessStartRequest(
    @param:JsonProperty("redirectUri")
    val redirectUri: String,
)

data class LichessStartResponse(
    @param:JsonProperty("authorizeUrl")
    val authorizeUrl: String,
    @param:JsonProperty("state")
    val state: String,
)

data class LichessCompleteRequest(
    @param:JsonProperty("code")
    val code: String,
    @param:JsonProperty("state")
    val state: String,
)

data class ChessComStartRequest(
    @param:JsonProperty("username")
    val username: String,
)

data class ChessComChallengeDto(
    @param:JsonProperty("username")
    val username: String,
    @param:JsonProperty("token")
    val token: String,
    @param:JsonProperty("instructions")
    val instructions: String,
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class ChessComVerifyResponse(
    @param:JsonProperty("verified")
    val verified: Boolean,
    @param:JsonProperty("account")
    val account: LinkedAccountDto? = null,
)

data class OnboardingStateDto(
    @param:JsonProperty("completed")
    val completed: Boolean,
    @param:JsonProperty("links")
    val links: List<LinkedAccountDto>,
    /**
     * The platform's cut of a decisive staked game, in basis points — what the
     * wizard's money step computes its example fee and payout from. Nullable so
     * the field stays additive; the service always fills it.
     */
    @param:JsonProperty("settlementRakeBps")
    val settlementRakeBps: Int? = null,
)

/**
 * Onboarding finish payload. The client never sends a rating number — the seed is
 * resolved server-side from the (server-verified) linked account, else from this
 * self-assessed level, else nothing is seeded (Skip).
 */
data class OnboardingCompleteRequest(
    @param:JsonProperty("selfAssessedLevel")
    val selfAssessedLevel: StrengthLevel? = null,
    @param:JsonProperty("recordCamera")
    val recordCamera: Boolean = false,
    @param:JsonProperty("recordScreen")
    val recordScreen: Boolean = false,
)
