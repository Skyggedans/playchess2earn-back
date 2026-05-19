package com.playchess2earn.chess.game

import com.playchess2earn.chess.shared.web.StompErrorCode
import com.playchess2earn.chess.shared.web.StompException


class GameException(code: StompErrorCode, message: String, val gameId: String) :
    StompException(code, message) {
    override val destination
        get() = String.format(TOPIC_GAME_ID_ERRORS, gameId)

    companion object {
        private const val TOPIC_GAME_ID_ERRORS = "/topic/game/%s/errors"
    }
}