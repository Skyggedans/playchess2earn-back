package com.playchess2earn.chess.player

import com.playchess2earn.chess.player.dto.PlayersResponseDto
import com.playchess2earn.chess.player.dto.PlayersStatsDto
import com.playchess2earn.chess.player.dto.PlayersTopEarnersDto
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.chess.Speed
import com.playchess2earn.chess.user.UserService
import org.springframework.data.domain.Pageable
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController


@RestController
@RequestMapping("/players")
class PlayerController(
    private val playerService: PlayerService,
    private val topEarnersCache: PlayerTopEarnersCache,
    private val userService: UserService,
) {
    /**
     * The players leaderboard, paged, filtered and sorted. Public; the viewer (if
     * any) gets `following` flags. All filter params are optional.
     * `status=playing|online|idle` narrows by presence; `titles`/`speeds`/`stakes`
     * are repeatable.
     *
     * `?sort=` accepts the [PlayerSortKey] wire names and nothing else — see
     * [parseSorting].
     */
    @GetMapping
    fun getPlayers(
        pageable: Pageable,
        authentication: Authentication?,
        @RequestParam(required = false) ratingMin: Int?,
        @RequestParam(required = false) ratingMax: Int?,
        @RequestParam(required = false) country: String?,
        @RequestParam(required = false) search: String?,
        @RequestParam(required = false) status: String?,
        @RequestParam(required = false) titles: List<String>?,
        @RequestParam(required = false) speeds: List<String>?,
        @RequestParam(required = false) stakes: List<String>?,
        @RequestParam(required = false) category: String?,
    ): PlayersResponseDto {
        val filter = PlayerFilter(
            ratingMin = ratingMin,
            ratingMax = ratingMax,
            country = country,
            search = search,
            playing = status.equals("playing", ignoreCase = true),
            online = status.equals("online", ignoreCase = true),
            idle = status.equals("idle", ignoreCase = true),
            titles = PlayerTitleFilter.parse(titles.orEmpty()),
            speeds = speeds.orEmpty().mapNotNull(::parseSpeed),
            stakes = stakes.orEmpty().mapNotNull(StakeBucket::parse),
            categorySpeed = category?.let(::parseSpeed),
            categoryVariant = category?.let(::parseVariant),
        )

        return playerService.getPlayers(viewerId(authentication), pageable, filter, PlayerSorting.from(pageable))
    }

    /**
     * Headline counts for the players header and the lobby's live strip
     * (public). `online` is what the Online filter lists for this viewer, the
     * viewer included; a guest gets the publicly visible set.
     */
    @GetMapping("/stats")
    fun stats(authentication: Authentication?): PlayersStatsDto = playerService.getStats(viewerId(authentication))

    /**
     * Who is up the most this week (public).
     *
     * May come back with fewer than six rows, or none: the board keeps only
     * players actually in profit, so a quiet week is a short rail.
     */
    @GetMapping("/top-earners")
    fun topEarners(): PlayersTopEarnersDto = topEarnersCache.getWeeklyTopEarners()

    private fun parseSpeed(value: String): Speed? =
        Speed.entries.firstOrNull { it.name.equals(value, ignoreCase = true) }

    private fun parseVariant(value: String): GameVariant? =
        GameVariant.entries.firstOrNull { it.name.equals(value, ignoreCase = true) }

    /** The signed-in user's id, or null for an anonymous request. */
    private fun viewerId(authentication: Authentication?): Long? {
        if (authentication == null || authentication.principal is String) {
            return null
        }

        return userService.getAuthenticatedUser(authentication).id
    }
}
