package com.playchess2earn.chess.puzzle

import com.playchess2earn.chess.puzzle.dto.PuzzleLeaderboardRowDto
import com.playchess2earn.chess.shared.config.RedisConfig
import com.playchess2earn.chess.shared.rating.playerTitleLabel
import org.springframework.cache.annotation.Cacheable
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * The seven-day top-earners slice, cached for everyone.
 *
 * Its own bean on purpose. Spring's cache advice is proxy-based, so a
 * `@Cacheable` method called from elsewhere *inside* [PuzzleQueryService] never
 * reaches the interceptor — which is exactly what happened: the annotation sat
 * on a method only ever invoked as `this.getTopEarners()`, so it had never once
 * fired and the aggregate ran on every hub load. Splitting it out means a future
 * in-class caller cannot silently re-break it.
 *
 * The badge follows the players board and the profile — `playerTitleLabel`,
 * the verified title first and otherwise the tier the headline rating earns —
 * so one player never wears two different badges across the app. Only the
 * existing nullable `title` is filled; the cached row gains no field, so an
 * entry written before this change still reads (the mapper omits nulls) and no
 * cache key bump is needed.
 *
 * The TTL lives with the cache manager in [RedisConfig].
 */
@Service
class PuzzleLeaderboardCache(
    private val leaderboardRepository: PuzzleLeaderboardRepository,
) {
    @Cacheable(value = [RedisConfig.CACHE_PUZZLE_LEADERBOARD], key = "'top'")
    @Transactional(readOnly = true)
    fun getTopEarners(): List<PuzzleLeaderboardRowDto> =
        leaderboardRepository
            .findTopEarners(LEADERBOARD_DAYS, LEADERBOARD_SIZE)
            .mapIndexed { index, row ->
                PuzzleLeaderboardRowDto(
                    rank = index + 1,
                    nickname = row.nickname,
                    avatarUrl = row.avatarUrl,
                    title = playerTitleLabel(row.title, row.rating),
                    solved = row.solved,
                    earned = row.earned,
                )
            }

    companion object {
        const val LEADERBOARD_DAYS = 7

        private const val LEADERBOARD_SIZE = 5
    }
}
