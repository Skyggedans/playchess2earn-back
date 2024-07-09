package com.playchess2earn.chess.exception

class ApiException(val code: Int, message: String) : RuntimeException(message)