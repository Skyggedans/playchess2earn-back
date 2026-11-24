package com.playchess2earn.chess.fairplay.dto

import com.playchess2earn.chess.fairplay.FairPlayConsentScope
import com.playchess2earn.chess.game.GameSide
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.chess.Speed
import jakarta.validation.constraints.Min
import java.math.BigDecimal

/**
 * The detector's full working for one accused player.
 *
 * Never public. The wording that reaches the public case carries no numbers at
 * all, precisely so this can carry all of them: a moderator being asked to end
 * somebody's account needs the measurements and the sample sizes, not a score.
 */
data class FairPlayDossierDto(
    val nickname: String,
    val modelVersion: Int,
    val aggregateRisk: Double?,
    val gamesConsidered: Int,
    val gamesOverFloor: Int,
    val games: List<FairPlayGameDto>,
    /** Paid puzzle sessions the puzzle score reported (EG-818), beside the games, never averaged with them. */
    val puzzles: List<FairPlayPuzzleDto> = emptyList(),
)

/**
 * One paid puzzle session the puzzle score reported (EG-818). [detailsJson] is
 * the score's working — sample size, solve-rate z, median pace on hard
 * puzzles, the sub-scores — as the puzzle module wrote it.
 */
data class FairPlayPuzzleDto(
    val sessionId: String,
    val seat: Int,
    val playedAt: Long?,
    val stake: BigDecimal?,
    val risk: Double?,
    val reasons: List<String>,
    val heldUntil: Long?,
    val clearedAt: Long?,
    val detailsJson: String?,
)

data class FairPlayGameDto(
    val gameId: String,
    val roundNumber: Int,
    val side: GameSide,
    val playedAt: Long?,
    val variant: GameVariant,
    val speed: Speed,
    val stake: BigDecimal?,
    val recorded: Boolean,
    val rating: Int?,
    val opponentRating: Int?,
    val risk: Double?,
    val contextWeight: Double,
    /** True when the game could not support a score; [reason] says why. */
    val insufficient: Boolean,
    val reason: String?,
    val engine: String?,
    val engineVersion: String?,
    val moveTimeMs: Int?,
    val totalPlies: Int,
    val scoredPlies: Int,
    val criticalPlies: Int,
    val signals: List<FairPlaySignalDto>,
    /** Raw per-ply detail for the chart; may be empty when it was not kept. */
    val plies: List<FairPlayPlyDto>,
)

/**
 * One signal, with the numbers behind it and a plain-language reading.
 *
 * [sampleSize] is shown next to every score on purpose: "agreed on 12 of 12
 * hard moves" and "on 40 of 48" are different claims, and a panel that cannot
 * see which one it is being shown cannot weigh it.
 */
data class FairPlaySignalDto(
    val name: String,
    val score: Double?,
    val weight: Double,
    val plainLanguage: String,
    val sampleSize: Int?,
    val measurements: Map<String, Double?>,
)

data class FairPlayPlyDto(
    val ply: Int,
    val difficulty: Double?,
    val thinkMs: Long?,
    val matched: Boolean?,
    val cpLoss: Int?,
    val usable: Boolean?,
)

/**
 * A player's fair-play consent as the client reads it (EG-825). A scope is
 * null when it was never granted, has been revoked, or was granted for an
 * older version than [currentVersion].
 */
data class FairPlayConsentDto(
    val currentVersion: Int,
    val proctoring: FairPlayConsentGrantDto?,
    val arena: FairPlayConsentGrantDto?,
)

data class FairPlayConsentGrantDto(
    val version: Int,
    /** Epoch milliseconds. */
    val grantedAt: Long,
)

/** A grant: the scope, and the version of the text the player read. */
data class FairPlayConsentRequestDto(
    val scope: FairPlayConsentScope,
    @field:Min(1)
    val version: Int,
)
