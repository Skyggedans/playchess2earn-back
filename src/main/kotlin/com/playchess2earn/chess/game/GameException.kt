package com.playchess2earn.chess.game

import com.playchess2earn.chess.shared.web.StompErrorCode
import com.playchess2earn.chess.shared.web.StompException

/**
 * [destination] is the game's topic, not its error topic: `ControllerAdvice`
 * appends `/errors` once. This class used to append it as well, so every game
 * error was published to `/topic/game/{id}/errors/errors` — one segment deeper
 * than the client subscribes — and no STOMP error has ever reached a client.
 *
 * [userId] makes a refusal private. A stake refused for one player's balance
 * or play limits is that player's business, and the game's error topic reaches
 * the opponent and every spectator (GR-INTER-16). The per-user subtree is
 * owner-only, as for `ChatException`.
 */
class GameException(
    code: StompErrorCode,
    message: String,
    val gameId: String,
    val userId: Long? = null,
) : StompException(code, message) {
    override val destination
        get() = String.format(TOPIC_GAME_ID, gameId)

    override val errorDestination: String
        get() = userId?.let { "/topic/user/$it/game/errors" } ?: super.errorDestination

    companion object {
        private const val TOPIC_GAME_ID = "/topic/game/%s"
    }
}
