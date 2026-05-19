package com.playchess2earn.chess.shared.exception

import org.springframework.http.HttpStatusCode
import org.springframework.web.server.ResponseStatusException


open class ApiException(code: HttpStatusCode, message: String?) : ResponseStatusException(code, message)