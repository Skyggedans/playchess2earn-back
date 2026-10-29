package com.playchess2earn.chess.livekit

import com.playchess2earn.chess.game.CaptureBoard
import com.playchess2earn.chess.game.CaptureLookPort
import com.playchess2earn.chess.game.GameCaptureService
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.game.GameSide
import com.playchess2earn.chess.game.GameStatus
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.chess.GameType
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Async
import org.springframework.stereotype.Service

/**
 * Watches the room of every live Full game outside tournaments (GR-PRES-17,
 * EG-639): each pass looks at what each seat has published and not muted,
 * and arms or stands down that seat's lapse through [GameCaptureService].
 *
 * The poll is what sees a mute: LiveKit sends no webhook for one, and its
 * clients mute rather than unpublish a camera or microphone whose device went
 * away. The track webhooks are only the fast path ([recheckSoon]).
 *
 * A board the rule cannot be applied to — a room LiveKit cannot list, a round
 * that is not being recorded — has every lapse stood down, so nobody is
 * blamed for the platform, and the next pass that can read the room arms
 * afresh. What a lapse that runs out does is `GameService`'s sweep.
 *
 * Holds no transaction: each read is the repository's own, and the LiveKit
 * call waits on the network with no row held. Arena boards are outside the
 * rule and are never asked for. Nothing runs while the anti-cheat master
 * switch is off.
 */
@Service
class CaptureMonitorService(
    private val gameRepository: GameRepository,
    private val look: CaptureLookPort,
    private val gameCapture: GameCaptureService,
    private val antiCheat: AntiCheatProperties,
) {
    /** One pass over every live Full board outside tournaments (GR-PRES-17). */
    fun pollOnce() {
        if (!antiCheat.enabled) return

        gameRepository.findCaptureBoards(IN_PROGRESS, GameType.TOURNAMENT).forEach { board ->
            try {
                check(board)
            } catch (e: Exception) {
                // The board keeps whatever lapse it had, and the next pass
                // looks at it again.
                log.warn("Capture check of game {} failed: {}", board.gameId, e.message)
            }
        }
    }

    /** One board: each seat armed or stood down from what the room shows now. */
    fun check(board: CaptureBoard) {
        if (!antiCheat.enabled) return

        val lapsed = look.lapsedSides(board)

        if (lapsed == null) {
            gameCapture.standDown(board.gameId)

            return
        }

        GameSide.entries.forEach { side -> gameCapture.observe(board.gameId, side, side in lapsed) }
    }

    /**
     * The webhook's fast path: [gameId] looked at now, off the request thread.
     *
     * `@Async` holds only when another bean calls this through the proxy: the
     * webhook controller is that caller. A board that is no longer watched,
     * or a look that fails, leaves the next pass to judge it.
     */
    @Async
    fun recheckSoon(gameId: String) {
        if (!antiCheat.enabled) return

        try {
            gameRepository.findCaptureBoard(gameId, IN_PROGRESS, GameType.TOURNAMENT)?.let { check(it) }
        } catch (e: Exception) {
            log.warn("Capture recheck of game {} failed: {}", gameId, e.message)
        }
    }

    private companion object {
        private val log = LoggerFactory.getLogger(CaptureMonitorService::class.java)

        /** The statuses of a round being played. */
        val IN_PROGRESS: List<GameStatus> = GameStatus.entries.filter { it.isInProgress }
    }
}
