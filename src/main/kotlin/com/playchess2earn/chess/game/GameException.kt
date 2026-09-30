package com.playchess2earn.chess.game

import com.playchess2earn.chess.shared.web.StompErrorCode
import com.playchess2earn.chess.shared.web.StompException

/**
 * A refused game command, published to the one player it is about, on their
 * own `/topic/user/{id}/game/errors` (GR-INTER-02). That is [userId] when the
 * refusal names its player — a stake refused for one player's balance or play
 * limits (GR-INTER-16) — and otherwise whoever sent the command. It used to go
 * to the game's error topic, which the opponent and every spectator read, so
 * one player's refused move or offer was the whole room's business (EG-430).
 * The per-user subtree is owner-only, as for `ChatException`.
 *
 * [destination] is the game's topic, kept for the logs and for anything that
 * needs to know which board refused.
 */
class GameException(
    code: StompErrorCode,
    message: String,
    val gameId: String,
    val userId: Long? = null,
) : StompException(code, message) {
    override val destination
        get() = String.format(TOPIC_GAME_ID, gameId)

    override fun errorDestinationFor(senderId: Long?): String? = (userId ?: senderId)?.let { "/topic/user/$it/game/errors" }

    companion object {
        private const val TOPIC_GAME_ID = "/topic/game/%s"
    }
}
