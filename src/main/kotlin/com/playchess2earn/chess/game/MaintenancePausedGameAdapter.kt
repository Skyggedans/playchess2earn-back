package com.playchess2earn.chess.game

import com.playchess2earn.chess.game.dto.StompGameDto
import com.playchess2earn.chess.shared.maintenance.PausedGamePort
import com.playchess2earn.chess.shared.maintenance.PausedGameSnapshot
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component


/**
 * Answers [PausedGamePort] for the maintenance wall.
 *
 * Thin on purpose — the running-games list, and its cache, already exist in
 * [RunningGamesService]; only the clocks are read again from the row (see
 * [asOfNow]). Same split as [SeoGameAdapter] over the game services.
 */
@Component
class MaintenancePausedGameAdapter(
    private val runningGamesService: RunningGamesService,
    private val gameRepository: GameRepository,
    private val gameMapper: GameMapper,
) : PausedGamePort {
    private val log = LoggerFactory.getLogger(MaintenancePausedGameAdapter::class.java)

    /**
     * The most recently touched running game, which is the one the player was
     * looking at when the lights went out. Showing a list would turn a
     * reassurance into a chore.
     */
    override fun pausedGameOf(userId: Long): PausedGameSnapshot? =
        runningGamesService
            .getRunningGames(userId)
            .firstOrNull()
            ?.let { listed ->
                val game = asOfNow(listed)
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
                    whiteClockSeconds = game.whitePlayerTime?.let(::seconds),
                    blackClockSeconds = game.blackPlayerTime?.let(::seconds),
                    // The stake rides on the lobby record: `stakeAmount` on the
                    // frame is a settlement figure and stays null until the game
                    // is over, which is exactly when this screen is not shown.
                    stakeUsd = game.lobby?.bet,
                    viewerSide = if (isWhite) GameSide.WHITE.name else GameSide.BLACK.name,
                )
            }

    /**
     * The game as it stands now. The running-games list is cached as of the
     * last move, so its clock on move still counts the time spent before the
     * wall; mapped again from the row it leaves the wall out (EG-505) and reads
     * what was left when the platform went down -- the card's "clocks frozen
     * at". The list is the fallback: the config wall may be up because the
     * database is the thing being worked on.
     */
    private fun asOfNow(listed: StompGameDto): StompGameDto =
        try {
            gameRepository.findById(listed.id).map(gameMapper::mapToStompDto).orElse(listed)
        } catch (e: Exception) {
            log.warn("Paused game {} shown from the running-games list: {}", listed.id, e.message)

            listed
        }

    /**
     * The game clocks are milliseconds; the card reads whole seconds. Rounded
     * up, as the board's clock is: the last second reads 0:01 until it has
     * gone.
     */
    private fun seconds(millis: Int): Int = (millis.coerceAtLeast(0) + MILLIS_PER_SECOND - 1) / MILLIS_PER_SECOND

    private companion object {
        const val MILLIS_PER_SECOND = 1_000
    }
}
