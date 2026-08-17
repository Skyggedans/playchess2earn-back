package com.playchess2earn.chess.game

import com.playchess2earn.chess.shared.web.StompErrorCode
import com.playchess2earn.chess.shared.web.StompException

/**
 * [destination] is the game's topic, not its error topic: `ControllerAdvice`
 * appends `/errors` once. This class used to append it as well, so every game
 * error was published to `/topic/game/{id}/errors/errors` — one segment deeper
 * than the client subscribes — and no STOMP error has ever reached a client.
 */
class GameException(
    code: StompErrorCode,
    message: String,
    val gameId: String,
) : StompException(code, message) {
    override val destination
        get() = String.format(TOPIC_GAME_ID, gameId)

    companion object {
        private const val TOPIC_GAME_ID = "/topic/game/%s"
    }
}
