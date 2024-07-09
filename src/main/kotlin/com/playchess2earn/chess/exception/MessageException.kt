package com.playchess2earn.chess.exception

class MessageException(val code: Int, message: String) : RuntimeException(message)