package com.playchess2earn.chess.game

import com.playchess2earn.chess.user.UserGameStats
import com.playchess2earn.chess.user.UserGameStatsProvider
import org.springframework.stereotype.Component


/**
 * Supplies the `user` module's profile game aggregates from the game history,
 * so `user` stays free of a dependency on `game` (inverting what would
 * otherwise be a module cycle).
 */
@Component
class UserGameStatsAdapter(
    private val gameRepository: GameRepository,
) : UserGameStatsProvider {
    override fun statsFor(userId: Long): UserGameStats = UserGameStats(
        timePlayedMs = gameRepository.sumPlayedMs(userId, GameStatus.FINISHED),
        gamesCompleted = gameRepository.countByUserAndStatuses(userId, GameStatus.FINISHED).toInt(),
        gamesStarted = gameRepository.countByUserAndStatuses(userId, GameStatus.ENDED).toInt(),
    )
}
