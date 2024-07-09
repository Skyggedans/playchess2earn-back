package com.playchess2earn.chess.exception

import com.playchess2earn.chess.dto.stomp.StompGameDto

data class GameExceptionDto(
    val code: Int, val message: String?, val game: StompGameDto?
)