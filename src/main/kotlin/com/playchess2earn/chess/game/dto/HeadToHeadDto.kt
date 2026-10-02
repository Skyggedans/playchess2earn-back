package com.playchess2earn.chess.game.dto

/**
 * The head-to-head record between the two players at one board (mockup
 * `HistoryDropdown`).
 *
 * Everything is expressed from the seats of the game being watched, not of the
 * game being listed: colours swap between rematches, so a row is flipped where
 * needed to keep each player in their own column. [whiteScore] and
 * [blackScore] count every board the two have ever finished — half a point each
 * for a draw, which is why they are fractional — while [rounds] carries only
 * the most recent page of them.
 */
data class HeadToHeadDto(
    val whiteNickname: String? = null,
    val blackNickname: String? = null,
    val whiteScore: Double = 0.0,
    val blackScore: Double = 0.0,
    val matchWhiteScore: Int? = null,
    val matchBlackScore: Int? = null,
    /** Boards behind the score, which is more than [rounds] lists. */
    val boards: Int = 0,
    val rounds: List<HeadToHeadRoundDto> = emptyList(),
)

/**
 * One past board.
 *
 * The rating fields are null for a casual board and for every board played
 * before they began to be recorded (migration V115) — the panel renders those
 * as "—" rather than guessing, because Glicko-2 is path-dependent and there is
 * nothing honest to reconstruct them from.
 *
 * [playedAt] is epoch milliseconds: this service has no JSR-310 Jackson module,
 * so an `Instant` on a DTO would serialise into a 500.
 */
data class HeadToHeadRoundDto(
    val gameId: String,
    val roundNumber: Int,
    val playedAt: Long? = null,
    /** 1.0 win / 0.5 draw / 0.0 loss for the watched game's white player. */
    val whiteScore: Double = 0.5,
    val whiteRatingAfter: Int? = null,
    val whiteRatingDelta: Int? = null,
    val blackRatingAfter: Int? = null,
    val blackRatingDelta: Int? = null,
    val annulled: Boolean = false,
)
