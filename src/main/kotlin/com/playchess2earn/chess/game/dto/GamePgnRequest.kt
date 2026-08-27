package com.playchess2earn.chess.game.dto

import jakarta.validation.constraints.NotEmpty
import jakarta.validation.constraints.Size

/**
 * Which games to export, by id.
 *
 * Ids rather than filters, because the filters do not exist on this side: the
 * games table filters, sorts and pages entirely in the client, over the whole
 * history, and two of the things it filters on (a bookmark, a tournament) have
 * no column behind them at all. An endpoint taking `?variant=&speed=` would be
 * a second copy of a filter model that has no first copy, and would drift from
 * the table the moment a filter was added. The client already holds the list it
 * is showing; it sends that.
 */
data class GamePgnRequest(
    @field:NotEmpty(message = "Nothing to export")
    @field:Size(max = 500, message = "Too many games in one export")
    val gameIds: List<String> = emptyList(),
)
