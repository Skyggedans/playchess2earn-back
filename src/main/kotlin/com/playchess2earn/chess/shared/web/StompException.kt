package com.playchess2earn.chess.shared.web


abstract class StompException(
    val code: StompErrorCode,
    message: String
) : RuntimeException(message) {
    abstract val destination: String
}