package com.playchess2earn.chess.lobby

import com.fasterxml.jackson.annotation.JsonIgnore
import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonTypeName
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameVariant
import java.math.BigDecimal

/**
 * The terms two players must agree on before they can be paired.
 *
 * [side] is deliberately NOT part of [pool]: a colour preference must not split
 * the pool in two and halve everyone's liquidity. It is honoured at seating
 * instead — see [MatchmakingService.assignSides].
 *
 * Nor is [screenCapable], for the same reason: a phone's Full search still
 * meets a desktop's. It is the seeker's own declaration (GR-PRES-17, EG-639),
 * handed to the seat the pairing ends in — see [MatchmakingSettlement.start].
 * Null when the client declared nothing, and then not written at all: the
 * redis mapper refuses unknown fields, so a replica still on the previous
 * build reads every seek the old client causes during a rolling deploy.
 */
@JsonTypeName("MatchmakingCriteria")
@JsonInclude(JsonInclude.Include.NON_NULL)
data class MatchmakingCriteria(
    val variant: GameVariant,
    val timeLimit: GameTimeLimit,
    val time: Int,
    val timeIncrement: Int,
    val bet: BigDecimal,
    val recordable: Boolean,
    val side: GameSideSelection = GameSideSelection.RANDOM,
    val screenCapable: Boolean? = null,
) {
    /**
     * The queue this seek belongs in. Everything that must match exactly is in
     * the key, so a pool read never has to re-check compatibility.
     *
     * Recordability is part of it because it is a real term of the game, not a
     * display setting: a player who came to be recorded and one who refuses to be
     * are not offering each other the same game.
     *
     * Never serialised: Jackson writes getters, and this record round-trips
     * through Redis, so leaving it in would write a field the constructor cannot
     * read back — a failure that only shows up on the *second* search, when the
     * stored seek is first read.
     */
    @get:JsonIgnore
    val pool: String
        get() =
            listOf(
                variant.name,
                timeLimit.name,
                time.toString(),
                timeIncrement.toString(),
                bet.stripTrailingZeros().toPlainString(),
                recordable.toString(),
            ).joinToString(":")
}

/** One player waiting in a pool. */
@JsonTypeName("MatchmakingSeek")
data class MatchmakingSeek(
    val id: String,
    val userId: Long,
    val rating: Int,
    val criteria: MatchmakingCriteria,
    val queuedAtEpochMs: Long,
)

/**
 * Two seeks the engine has brought together, waiting for both confirmations.
 *
 * Purely in-flight state: it lives in Redis with a TTL and never reaches the
 * database. Nothing is persisted until both players have confirmed, which is
 * what keeps a declined or abandoned pairing from leaving a half-made game row
 * and a stranded stake behind.
 */
@JsonTypeName("MatchmakingPairing")
data class MatchmakingPairing(
    val id: String,
    val white: MatchmakingSeek,
    val black: MatchmakingSeek,
    val expiresAtEpochMs: Long,
    val whiteAccepted: Boolean = false,
    val blackAccepted: Boolean = false,
) {
    /** Derived, so not serialised — see [MatchmakingCriteria.pool]. */
    @get:JsonIgnore
    val bothAccepted: Boolean
        get() = whiteAccepted && blackAccepted

    fun includes(userId: Long): Boolean = white.userId == userId || black.userId == userId

    fun seekOf(userId: Long): MatchmakingSeek = if (white.userId == userId) white else black

    fun opponentOf(userId: Long): MatchmakingSeek = if (white.userId == userId) black else white

    fun acceptedBy(userId: Long): Boolean = if (white.userId == userId) whiteAccepted else blackAccepted

    fun withAcceptance(userId: Long): MatchmakingPairing =
        if (white.userId == userId) copy(whiteAccepted = true) else copy(blackAccepted = true)
}
