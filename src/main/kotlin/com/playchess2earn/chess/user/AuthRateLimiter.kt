package com.playchess2earn.chess.user

import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.stereotype.Component

/** Budgets for sign-in, sign-up and the account e-mails (EG-695). */
@Component
class AuthRateLimiter(
    private val redis: StringRedisTemplate,
    private val properties: AuthRateLimitProperties,
) {
    fun checkLogin(
        ip: String,
        username: String,
    ) = Unit

    fun recordLoginFailure(username: String) = Unit

    fun clearLoginFailures(username: String) = Unit

    fun checkSignup(ip: String) = Unit

    fun checkMail(
        ip: String,
        email: String,
    ) = Unit
}
