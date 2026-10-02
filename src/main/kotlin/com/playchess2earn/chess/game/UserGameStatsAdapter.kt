package com.playchess2earn.chess.game

import com.playchess2earn.chess.user.UserGameStats
import com.playchess2earn.chess.user.UserGameStatsProvider
import org.springframework.stereotype.Component


/**
 * Supplies the `user` module's profile game aggregates from the game history,
 * so `user` stays free of a dependency on `game` (inverting what would
 * otherwise be a module cycle).
 *
 * Counted in rounds (EG-490), so these agree with the history the Games tab
 * lists: a finished round is a game completed, a finished or aborted one a
 * game started.
 */
@Component
class UserGameStatsAdapter(
    private val gameRoundRepository: GameRoundRepository,
) : UserGameStatsProvider {
    override fun statsFor(userId: Long): UserGameStats = UserGameStats(
        timePlayedMs = gameRoundRepository.sumPlayedMsOfPlayer(userId, GameStatus.FINISHED),
        gamesCompleted = gameRoundRepository.countRoundsOfPlayer(userId, GameStatus.FINISHED).toInt(),
        gamesStarted = gameRoundRepository.countRoundsOfPlayer(userId, GameStatus.ENDED).toInt(),
    )
}
