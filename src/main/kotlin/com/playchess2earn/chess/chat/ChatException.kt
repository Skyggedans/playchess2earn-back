package com.playchess2earn.chess.chat

import com.playchess2earn.chess.shared.web.StompErrorCode
import com.playchess2earn.chess.shared.web.StompException


class ChatException(code: StompErrorCode, message: String, val gameId: String) :
    StompException(code, message) {
    override val destination
        get() = String.format(TOPIC_GAME_ID_CHAT_ERRORS, gameId)

    companion object {
        private const val TOPIC_GAME_ID_CHAT_ERRORS = "/topic/game/%s/chat/errors"
    }
}