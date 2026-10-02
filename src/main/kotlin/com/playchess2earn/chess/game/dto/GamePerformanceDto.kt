package com.playchess2earn.chess.game.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.annotation.JsonTypeName
import java.math.BigDecimal

/**
 * The window a performance panel is asking about.
 *
 * A request parameter, never a column — so no `@Enumerated`, and nothing here
 * needs a Flyway migration to widen a CHECK constraint.
 */
enum class PerformancePeriod {
    DAY,
    WEEK,
    MONTH,
}

/**
 * One column of the profit chart: what the player netted inside the slice that
 * starts at [startAt].
 *
 * The slices partition the window exactly, so the client can label them from
 * [startAt] in the viewer's own zone rather than being sent English.
 */
@JsonTypeName("PerformanceBucketDto")
data class PerformanceBucketDto(
    @param:JsonProperty("startAt")
    val startAt: Long,
    @param:JsonProperty("net")
    val net: BigDecimal,
)

/**
 * A player's own numbers over one window: what they won, how they played, and
 * where their rating stands.
 *
 * Money and games are counted over different populations on purpose. [games],
 * [wins], [losses] and [draws] cover every finished round, casual included —
 * "games played" that skipped the unstaked ones would be a lie. A round a
 * fair-play verdict annulled is a game and none of the three (EG-445). [net],
 * [previousNet] and [biggestWin] cover only staked rounds, read by the money
 * rule in `RoundSeatSql`: what the ledger moved wherever the game was escrowed,
 * and otherwise what the round was played for.
 *
 * The nullable fields are nullable because "unknown" and "zero" are different
 * statements: [netPct] has no meaning against an empty previous window,
 * [biggestWin] has none when nothing was won, and [nextTitle] has none at the
 * top of the ladder. The client renders each of them as a dash, not a zero.
 */
@JsonTypeName("GamePerformanceDto")
@JsonInclude(JsonInclude.Include.NON_NULL)
data class GamePerformanceDto(
    @param:JsonProperty("userId")
    val userId: Long,
    @param:JsonProperty("period")
    val period: PerformancePeriod,
    /** Inclusive, epoch millis — a UTC calendar boundary. */
    @param:JsonProperty("windowStart")
    val windowStart: Long,
    /** Exclusive, epoch millis. */
    @param:JsonProperty("windowEnd")
    val windowEnd: Long,
    @param:JsonProperty("net")
    val net: BigDecimal,
    @param:JsonProperty("previousNet")
    val previousNet: BigDecimal,
    /** Null when the previous window netted nothing: no ratio to state. */
    @param:JsonProperty("netPct")
    val netPct: Int? = null,
    @param:JsonProperty("games")
    val games: Int,
    @param:JsonProperty("wins")
    val wins: Int,
    @param:JsonProperty("losses")
    val losses: Int,
    @param:JsonProperty("draws")
    val draws: Int,
    @param:JsonProperty("ratingDelta")
    val ratingDelta: Int,
    @param:JsonProperty("rating")
    val rating: Int,
    @param:JsonProperty("title")
    val title: String? = null,
    /**
     * The floor of the tier [rating] currently sits in, so a client can draw
     * progress across the band without a second copy of the ladder. Null below
     * the bottom rung, where the band starts at zero.
     */
    @param:JsonProperty("titleRating")
    val titleRating: Int? = null,
    /** Null at the top of the ladder — there is nothing above GM. */
    @param:JsonProperty("nextTitle")
    val nextTitle: String? = null,
    @param:JsonProperty("nextTitleRating")
    val nextTitleRating: Int? = null,
    /** Largest single-round net. Null when no staked round was won. */
    @param:JsonProperty("biggestWin")
    val biggestWin: BigDecimal? = null,
    /** Wins in a row at the end of the window. */
    @param:JsonProperty("currentWinStreak")
    val currentWinStreak: Int,
    /** The longest run of wins anywhere inside the window. */
    @param:JsonProperty("bestWinStreak")
    val bestWinStreak: Int,
    @param:JsonProperty("chart")
    val chart: List<PerformanceBucketDto>,
)
