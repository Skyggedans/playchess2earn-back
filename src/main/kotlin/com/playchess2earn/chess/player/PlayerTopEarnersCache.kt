package com.playchess2earn.chess.player

import com.playchess2earn.chess.game.GameStatus
import com.playchess2earn.chess.game.WatchHighlightsRepository
import com.playchess2earn.chess.player.dto.PlayerEarnerRowDto
import com.playchess2earn.chess.player.dto.PlayersTopEarnersDto
import com.playchess2earn.chess.shared.config.RedisConfig
import com.playchess2earn.chess.shared.rating.playerTitleLabel
import com.playchess2earn.chess.user.UserRepository
import org.springframework.cache.annotation.Cacheable
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.time.Clock

/**
 * The catalog's weekly money rail, computed once for everyone.
 *
 * Its own bean on purpose, for the reason spelled out on [WatchHighlightsCache]:
 * Spring's cache advice is proxy-based, so a `@Cacheable` method invoked from
 * inside its own class never reaches the interceptor and the aggregate quietly
 * runs on every request.
 *
 * Not an extension of the hub's `/games/highlights`. That is one cached object
 * with a 60-second TTL because its pool rows carry LIVE badges; this is a week
 * with no badge on it, a five-minute TTL, and country / title / delta fields the
 * hub row has no use for. Sharing the object would drag one of the two windows
 * onto the wrong TTL.
 *
 * The SQL is shared, though — deliberately. `findTopEarners` is the same query
 * the hub rail runs, with a Monday bound instead of a midnight one, so the two
 * rails can never disagree about what a player won.
 */
@Service
class PlayerTopEarnersCache(
    private val highlightsRepository: WatchHighlightsRepository,
    private val userRepository: UserRepository,
    private val clock: Clock,
) {
    @Cacheable(value = [RedisConfig.CACHE_PLAYERS_TOP_EARNERS], key = "'week'")
    @Transactional(readOnly = true)
    fun getWeeklyTopEarners(): PlayersTopEarnersDto {
        val window = WeekWindow.containing(clock.instant())

        val leaders = highlightsRepository.findTopEarners(
            finishedStatuses = FINISHED_STATUSES,
            since = window.startDate,
            limit = RAIL_SIZE,
        )

        if (leaders.isEmpty()) {
            // `findTopEarners` keeps only players actually up on the week, so an
            // empty rail is a real answer, not a failure. The client shows a note
            // rather than six empty slots.
            return PlayersTopEarnersDto(period = PERIOD_WEEK, rows = emptyList())
        }

        val ids = leaders.map { it.userId }
        val previous = window.previous()
        val lastWeek = highlightsRepository.findEarningsBetween(
            finishedStatuses = FINISHED_STATUSES,
            from = previous.startDate,
            to = previous.endDate,
            userIds = ids,
        ).associate { it.userId to it.profit }
        val users = userRepository.findAllById(ids).associateBy { it.id }

        return PlayersTopEarnersDto(
            period = PERIOD_WEEK,
            rows = leaders.mapIndexed { index, row ->
                val user = users[row.userId]

                PlayerEarnerRowDto(
                    rank = index + 1,
                    userId = row.userId,
                    nickname = row.nickname,
                    avatarUrl = row.avatarUrl,
                    country = user?.country,
                    title = user?.let { playerTitleLabel(it.title, it.rating) },
                    games = row.games,
                    wins = row.wins,
                    earned = row.profit,
                    // Absent last week means they made nothing, not that the
                    // comparison is unavailable: the delta is the whole figure.
                    delta = row.profit - (lastWeek[row.userId] ?: BigDecimal.ZERO),
                )
            },
        )
    }

    private companion object {
        const val PERIOD_WEEK = "week"

        /** Six, per the design — one more than the hub rail carries. */
        const val RAIL_SIZE = 6

        val FINISHED_STATUSES = GameStatus.FINISHED.map { it.name }
    }
}
