package com.playchess2earn.chess.exception

import org.springframework.http.HttpStatusCode
import org.springframework.web.server.ResponseStatusException

class ApiException(code: HttpStatusCode, message: String?) : ResponseStatusException(code, message)