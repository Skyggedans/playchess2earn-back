package com.playchess2earn.chess.livekit

import com.playchess2earn.chess.shared.exception.ApiException
import org.springframework.http.HttpStatusCode


class LiveKitException(code: HttpStatusCode, message: String? = null) :
    ApiException(code, message) {
}