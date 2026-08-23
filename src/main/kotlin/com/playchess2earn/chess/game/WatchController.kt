package com.playchess2earn.chess.game

import com.playchess2earn.chess.game.dto.WatchHighlightsDto
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * What the Watch hub needs over HTTP, as opposed to over a topic.
 *
 * Public: the hub is watchable signed out, and none of this is anyone's private
 * business -- nicknames, prize pools and a day's winnings are already on the
 * boards themselves.
 */
@RestController
@RequestMapping("/games")
class WatchController(
    private val highlightsCache: WatchHighlightsCache,
) {
    /** Today's biggest pools and biggest winners — the hub's side rail. */
    @GetMapping("/highlights")
    fun highlights(): WatchHighlightsDto = highlightsCache.getHighlights()
}
