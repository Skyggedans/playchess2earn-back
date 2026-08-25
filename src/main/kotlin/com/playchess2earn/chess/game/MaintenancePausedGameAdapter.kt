package com.playchess2earn.chess.game

import com.playchess2earn.chess.shared.maintenance.PausedGamePort
import com.playchess2earn.chess.shared.maintenance.PausedGameSnapshot
import org.springframework.stereotype.Component


/**
 * Answers [PausedGamePort] for the maintenance wall.
 *
 * Thin on purpose — the running-games list, and its cache, already exist in
 * [RunningGamesService]. Same split as [SeoGameAdapter] over the game services.
 */
@Component
class MaintenancePausedGameAdapter(
    private val runningGamesService: RunningGamesService,
) : PausedGamePort {
    /**
     * The most recently touched running game, which is the one the player was
     * looking at when the lights went out. Showing a list would turn a
     * reassurance into a chore.
     */
    override fun pausedGameOf(userId: Long): PausedGameSnapshot? =
        runningGamesService
            .getRunningGames(userId)
            .firstOrNull()
            ?.let { game ->
                val isWhite = game.lobby?.whitePlayer?.id == userId

                PausedGameSnapshot(
                    gameId = game.id,
                    opponentNickname = if (isWhite) {
                        game.blackPlayerNickname ?: game.lobby?.blackPlayer?.nickname
                    } else {
                        game.whitePlayerNickname ?: game.lobby?.whitePlayer?.nickname
                    },
                    fen = game.fen,
                    moveNumber = game.fullMoves,
                    whiteClockSeconds = game.whitePlayerTime,
                    blackClockSeconds = game.blackPlayerTime,
                    // The stake rides on the lobby record: `stakeAmount` on the
                    // frame is a settlement figure and stays null until the game
                    // is over, which is exactly when this screen is not shown.
                    stakeUsd = game.lobby?.bet,
                    viewerSide = if (isWhite) GameSide.WHITE.name else GameSide.BLACK.name,
                )
            }
}
