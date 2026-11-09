package com.playchess2earn.chess.shared.exception

import org.springframework.http.HttpStatus
import java.time.Duration

/**
 * A 429 that says when to come back: `ControllerAdvice` answers it with a
 * `Retry-After` of [retryAfter], in whole seconds (EG-695).
 */
class RateLimitedException(
    val retryAfter: Duration,
    message: String = "Too many attempts. Try again later.",
) : ApiException(HttpStatus.TOO_MANY_REQUESTS, message)
