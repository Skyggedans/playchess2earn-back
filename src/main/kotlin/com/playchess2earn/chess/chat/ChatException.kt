package com.playchess2earn.chess.chat

import com.playchess2earn.chess.shared.web.StompErrorCode
import com.playchess2earn.chess.shared.web.StompException

/**
 * A refused post.
 *
 * [destination] is the **room's topic**, not the error topic — the `/errors`
 * suffix belongs to `StompException.errorDestination` and is appended once.
 * This class used to append it too, so every chat error was published to
 * `…/chat/errors/errors`, where nothing subscribes.
 *
 * [userId] is what makes a refusal private. Without it the error goes to the
 * room's companion error topic, which every reader is subscribed to — fine on
 * a two-player board, wrong in an arena where one person's "you're posting too
 * fast" would be shown to the whole field. The per-user topic subtree is
 * already guarded server-side so only its owner may subscribe, and it is a
 * plain topic, so it survives the Artemis relay in a way Spring's
 * user-destinations do not.
 */
class ChatException(
    code: StompErrorCode,
    message: String,
    override val destination: String,
    val userId: Long? = null,
) : StompException(code, message) {
    override val errorDestination: String
        get() = userId?.let { "/topic/user/$it/chat/errors" } ?: super.errorDestination
}
