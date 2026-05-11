package com.playchess2earn.chess.exception

import org.springframework.http.HttpStatusCode

class LiveKitException(code: HttpStatusCode, message: String? = null) :
    ApiException(code, message) {
}