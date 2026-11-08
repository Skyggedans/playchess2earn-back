package com.playchess2earn.chess.lobby.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.annotation.JsonTypeName
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.user.dto.UserDto
import jakarta.validation.constraints.DecimalMin
import jakarta.validation.constraints.Digits
import jakarta.validation.constraints.Min
import java.math.BigDecimal

/**
 * Where a seeker is in the pre-game flow. One value per screen in the mockup,
 * plus [IDLE] for "not searching" — which is what a fresh client gets back when
 * it asks to restore state.
 */
enum class MatchmakingPhase {
    IDLE,
    SEARCHING,
    PROPOSED,
    AWAITING_OPPONENT,
    MATCHED,
}

/**
 * The terms a seeker is searching on.
 *
 * [side] is a preference, not a constraint: it never narrows who you can be
 * paired with, it only decides who gets White when exactly one of the two asked
 * for a colour. [screenCapable] narrows nothing either: a phone's Full search
 * meets a desktop's.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
data class MatchmakingSearchDto(
    // Whole cents: refused here rather than by the escrow at the accept, a
    // pairing later, when the other player is already waiting (EG-692).
    @param:JsonProperty("bet")
    @field:DecimalMin("0.0")
    @field:Digits(integer = 16, fraction = 2)
    val bet: BigDecimal,
    @param:JsonProperty("time")
    @field:Min(0)
    val time: Int,
    @param:JsonProperty("timeIncrement")
    @field:Min(0)
    val timeIncrement: Int,
    @param:JsonProperty("timeLimit")
    val timeLimit: GameTimeLimit,
    @param:JsonProperty("variant")
    val variant: GameVariant,
    @param:JsonProperty("recordable")
    val recordable: Boolean,
    @param:JsonProperty("side")
    val side: GameSideSelection = GameSideSelection.RANDOM,
    /**
     * Whether the seeker's device can share a whole screen, sent with a Full
     * search (GR-PRES-17, EG-639) and carried into the seat the search ends
     * in: camera, microphone and the screen, or camera and microphone when
     * false. Absent from a client that does not declare, which leaves the seat
     * undeclared. Echoed back as it was sent.
     */
    @param:JsonProperty("screenCapable")
    val screenCapable: Boolean? = null,
)

/** The opponent a pairing proposes, and where each side's confirmation stands. */
@JsonInclude(JsonInclude.Include.NON_NULL)
data class MatchmakingPairingDto(
    @param:JsonProperty("id")
    val id: String,
    @param:JsonProperty("opponent")
    val opponent: UserDto,
    @param:JsonProperty("opponentRating")
    val opponentRating: Int,
    @param:JsonProperty("yourRating")
    val yourRating: Int,
    @param:JsonProperty("bet")
    val bet: BigDecimal,
    /** What the winner takes home — the stake doubled, less the settlement rake. */
    @param:JsonProperty("payout")
    val payout: BigDecimal,
    /** Wall-clock deadline in epoch millis; the countdown bar renders from it. */
    @param:JsonProperty("expiresAt")
    val expiresAt: Long,
    @param:JsonProperty("youAccepted")
    val youAccepted: Boolean,
    @param:JsonProperty("opponentAccepted")
    val opponentAccepted: Boolean,
    /**
     * How wide the accept window is, in seconds.
     *
     * The client draws a bar that empties over it, and had the number hard-coded
     * — so retuning [MatchmakingProperties.proposalTimeout] on the server would
     * have left the bar starting part-full or never reaching the end.
     */
    @param:JsonProperty("windowSeconds")
    val windowSeconds: Long,
)

/**
 * The whole pre-game state of one seeker, as one object.
 *
 * Every REST call and every push returns this same shape, so the client has a
 * single thing to render and no way to assemble a state the server never sent.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonTypeName("MatchmakingStateDto")
data class MatchmakingStateDto(
    @param:JsonProperty("phase")
    val phase: MatchmakingPhase,
    @param:JsonProperty("criteria")
    val criteria: MatchmakingSearchDto? = null,
    @param:JsonProperty("pairing")
    val pairing: MatchmakingPairingDto? = null,
    /** Set only on [MatchmakingPhase.MATCHED] — the game to navigate to. */
    @param:JsonProperty("gameId")
    val gameId: String? = null,
    @param:JsonProperty("pool")
    val pool: MatchmakingPoolStatsDto? = null,
)

/** Liquidity of one pool, for the "N searching · avg wait 12s" line. */
@JsonInclude(JsonInclude.Include.NON_NULL)
data class MatchmakingPoolStatsDto(
    @param:JsonProperty("searching")
    val searching: Long,
    /** Null until the pool has actually paired someone — better blank than invented. */
    @param:JsonProperty("averageWaitSeconds")
    val averageWaitSeconds: Int? = null,
)
