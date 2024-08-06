package com.playchess2earn.chess.exception

import com.playchess2earn.chess.enums.StompErrorCode

abstract class StompException(
    val code: StompErrorCode,
    message: String
) : RuntimeException(message) {
    abstract val destination: String
}