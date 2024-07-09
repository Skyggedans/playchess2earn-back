package com.playchess2earn.chess.exception

import com.playchess2earn.chess.dto.stomp.StompGameDto

class GameException(val destination: String, val code: Int, val game: StompGameDto, message: String) :
    RuntimeException(message)