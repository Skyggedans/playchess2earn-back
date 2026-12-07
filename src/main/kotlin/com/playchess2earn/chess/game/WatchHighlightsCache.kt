package com.playchess2earn.chess.game

import com.playchess2earn.chess.game.dto.WatchEarnerRowDto
import com.playchess2earn.chess.game.dto.WatchHighlightsDto
import com.playchess2earn.chess.game.dto.WatchPoolRowDto
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.config.RedisConfig
import org.springframework.cache.annotation.Cacheable
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Date

/**
 * The hub rail, computed once for everyone.
 *
 * Its own bean on purpose, for the reason spelled out on
 * [com.playchess2earn.chess.puzzle.PuzzleLeaderboardCache]: Spring's cache
 * advice is proxy-based, so a `@Cacheable` method invoked from inside its own
 * class never reaches the interceptor and the aggregate quietly runs on every
 * request. Keeping it alone in a bean means a future in-class caller cannot
 * re-break it.
 *
 * The TTL lives with the cache manager in [RedisConfig] and is deliberately
 * short: these rows carry LIVE badges, and a five-minute-old "live now" is a
 * lie rather than merely stale.
 */
@Service
class WatchHighlightsCache(
    private val highlightsRepository: WatchHighlightsRepository,
    private val clock: Clock,
) {
    @Cacheable(value = [RedisConfig.CACHE_WATCH_HIGHLIGHTS], key = "'hub'")
    @Transactional(readOnly = true)
    fun getHighlights(): WatchHighlightsDto {
        val now = clock.instant()

        val pools =
            highlightsRepository
                .findTopPools(
                    runningStatuses = RUNNING_STATUSES,
                    finishedStatuses = FINISHED_STATUSES,
                    since = Date.from(now.minus(POOL_WINDOW_HOURS, ChronoUnit.HOURS)),
                    limit = RAIL_SIZE,
                ).mapIndexed { index, row ->
                    WatchPoolRowDto(
                        rank = index + 1,
                        gameId = row.gameId,
                        whiteNickname = row.whiteNickname,
                        blackNickname = row.blackNickname,
                        variant = GameVariant.valueOf(row.variant),
                        pool = row.pool,
                        live = row.live,
                        whiteIsBot = row.whiteIsBot,
                        blackIsBot = row.blackIsBot,
                    )
                }

        val earners =
            highlightsRepository
                .findTopEarners(
                    finishedStatuses = FINISHED_STATUSES,
                    since = Date.from(utcMidnight(now)),
                    limit = RAIL_SIZE,
                ).mapIndexed { index, row ->
                    WatchEarnerRowDto(
                        rank = index + 1,
                        userId = row.userId,
                        nickname = row.nickname,
                        avatarUrl = row.avatarUrl,
                        games = row.games,
                        wins = row.wins,
                        profit = row.profit,
                    )
                }

        return WatchHighlightsDto(topPools = pools, topEarners = earners)
    }

    /** Midnight UTC of the day [now] falls in -- the rail says "since 00:00 UTC". */
    private fun utcMidnight(now: Instant): Instant = now.truncatedTo(ChronoUnit.DAYS)

    companion object {
        /** How far back a finished board still counts as one of today's pools. */
        const val POOL_WINDOW_HOURS = 24L

        private const val RAIL_SIZE = 5

        private val RUNNING_STATUSES =
            GameStatus.entries.filter { it.isInProgress }.map { it.name }

        private val FINISHED_STATUSES = GameStatus.FINISHED.map { it.name }
    }
}
