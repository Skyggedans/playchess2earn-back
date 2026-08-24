package com.playchess2earn.chess.activity.dto

import com.playchess2earn.chess.shared.chess.Speed
import java.math.BigDecimal

/**
 * What kind of thing happened. A DTO enum and nothing else — never
 * `@Enumerated` on an entity, so it carries no CHECK constraint and a new kind
 * needs no migration.
 *
 * The client renders its own sentence per kind, keyed off the name: the server
 * sends the parts, not the prose, for the reason `TrophyDto` states — copy is
 * the client's, and translating it here would mean a server-side i18n stack.
 */
enum class ActivityKind {
    /**
     * A day's play, rolled up by speed. Per-game rows are the Games tab's job;
     * a feed that listed every blitz game would be nothing else.
     */
    GAMES_PLAYED,
    TOURNAMENT_PRIZE,
    REFERRAL_BONUS,
    MISSION_REWARD,
    FAIRPLAY_REFUND,
    DEPOSIT,
    REPUTATION,
}

/** The W/D/L breakdown behind a [ActivityKind.GAMES_PLAYED] row. */
data class ActivityGameCountsDto(
    val games: Int,
    val wins: Int,
    val draws: Int,
    val losses: Int,
    val speed: Speed,
)

/**
 * One row of the profile activity feed. [at] is epoch milliseconds.
 *
 * Money fields are absent rather than zero when a visitor may not see them:
 * "we are not telling you" and "it was nothing" are different claims, and only
 * omission says the first (the `UserDto.lock` doctrine).
 */
data class ActivityEventDto(
    /** `"<kind>:<sourceId>"` — stable across pages, and the client's list key. */
    val id: String,
    val kind: ActivityKind,
    val at: Long,
    val amountUsd: BigDecimal? = null,
    val ratingDelta: Int? = null,
    val reputationDelta: Int? = null,
    /** A tournament's name — never a rendered sentence. */
    val subjectName: String? = null,
    val counts: ActivityGameCountsDto? = null,
    /** Tournament id or game id, for the deep link. */
    val targetId: String? = null,
)
