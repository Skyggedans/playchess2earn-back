package com.playchess2earn.chess.game.dto

/**
 * One page of live boards for the Watch hub.
 *
 * Carries [StompGameDto] rather than a slimmer REST-only shape so that the two
 * ways a board reaches the client -- this listing and the five-second broadcast
 * -- decode through the same model and the same mapper on the other side. A
 * second shape would be a second thing to keep in step for no gain.
 */
data class LiveGamesPageDto(
    val items: List<StompGameDto>,
    val total: Long,
    val page: Int,
    val size: Int,
)
