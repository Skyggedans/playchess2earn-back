package com.playchess2earn.chess.game

import com.playchess2earn.chess.game.dto.LiveGamesPageDto
import com.playchess2earn.chess.game.dto.WatchHighlightsDto
import com.playchess2earn.chess.shared.chess.GameVariant
import org.springframework.data.domain.PageRequest
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.math.BigDecimal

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
    private val gameMapper: GameMapper,
    private val gameRepository: GameRepository,
    private val viewerCounts: GameViewerCountService,
) {
    /** Today's biggest pools and biggest winners — the hub's side rail. */
    @GetMapping("/highlights")
    fun highlights(): WatchHighlightsDto = highlightsCache.getHighlights()

    /**
     * Live money boards, filtered server-side and paged.
     *
     * The hub's default view still rides the STOMP snapshot -- zero requests,
     * and already open. This is what a *filter* needs: the snapshot is a fixed
     * top-30 by stake, so narrowing it on the client can only ever show a subset
     * of thirty boards, however many are actually live.
     *
     * The broadcast's cap stays where it is. It goes to every connected visitor
     * at once, so raising it multiplies bandwidth by the whole audience; a
     * per-request read pages instead.
     */
    @GetMapping("/live")
    fun live(
        @RequestParam(required = false) variant: GameVariant?,
        @RequestParam(required = false) poolMin: BigDecimal?,
        @RequestParam(required = false) poolMax: BigDecimal?,
        @RequestParam(required = false) ratingMin: Int?,
        @RequestParam(required = false, defaultValue = "0") page: Int,
        @RequestParam(required = false, defaultValue = "24") size: Int,
    ): LiveGamesPageDto {
        val pageNumber = page.coerceAtLeast(0)
        val pageSize = size.coerceIn(1, MAX_PAGE_SIZE)

        val results =
            gameRepository.findLive(
                statuses = RUNNING_STATUSES,
                variant = variant,
                poolMin = poolMin,
                poolMax = poolMax,
                ratingMin = ratingMin,
                pageable = PageRequest.of(pageNumber, pageSize),
            )

        // Same shape the broadcast sends: moves dropped, headcount stamped.
        val games = results.content.map { gameMapper.mapToStompDto(it).copy(moves = null) }
        val rooms = games.associate { it.id to GameViewerCountService.gameRoom(it.id) }
        val byRoom = viewerCounts.counts(rooms.values.toList())
        val viewers = rooms.mapValues { byRoom[it.value] ?: 0 }

        return LiveGamesPageDto(
            items = games.map { it.copy(viewers = viewers[it.id] ?: 0) },
            total = results.totalElements,
            page = pageNumber,
            size = pageSize,
        )
    }

    private companion object {
        /** Bounded so one request cannot ask for the whole platform. */
        const val MAX_PAGE_SIZE = 50

        val RUNNING_STATUSES = GameStatus.entries.filter { it.isInProgress }
    }
}
