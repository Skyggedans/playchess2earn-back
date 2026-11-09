package com.playchess2earn.chess.user

import com.playchess2earn.chess.RedisTest
import com.playchess2earn.chess.shared.exception.RateLimitedException
import com.playchess2earn.chess.shared.web.ControllerAdvice
import com.playchess2earn.chess.shared.web.StompPushes
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.springframework.http.HttpStatus
import java.time.Duration

/**
 * The unauthenticated account endpoints are budgeted (EG-695), on a real
 * Redis, as every replica shares it.
 *
 * Nothing limited them: a script could try passwords against one account for
 * as long as it liked -- and with the withdrawal e-mail code off, a guessed
 * password was a withdrawal -- sign up without end, and have the reset form
 * mail any address over and over.
 */
class AuthRateLimiterRedisTest : RedisTest() {
    private val properties =
        AuthRateLimitProperties(
            loginPerIp = 5,
            failuresPerAccount = 3,
            signupPerIp = 2,
            mailsPerAddress = 2,
            mailsPerIp = 4,
        )

    private val limiter = AuthRateLimiter(stringRedisTemplate, properties)

    @Test
    fun `one address may try to sign in so many times in the window, then is refused with a 429`() {
        repeat(5) { i -> assertDoesNotThrow { limiter.checkLogin(IP, "user$i@example.com") } }

        val ex = assertThrows(RateLimitedException::class.java) { limiter.checkLogin(IP, "next@example.com") }

        assertThat(ex.statusCode).isEqualTo(HttpStatus.TOO_MANY_REQUESTS)
        assertThat(ex.retryAfter).isEqualTo(properties.loginWindow)
        assertDoesNotThrow { limiter.checkLogin(OTHER_IP, "next@example.com") }
    }

    @Test
    fun `an account that failed so many times is refused from any address, and another account is not`() {
        repeat(3) { limiter.recordLoginFailure("anna@example.com") }

        assertThrows(RateLimitedException::class.java) { limiter.checkLogin(OTHER_IP, "anna@example.com") }
        assertDoesNotThrow { limiter.checkLogin(OTHER_IP, "bella@example.com") }
    }

    @Test
    fun `the account is the same whatever the case of the address`() {
        repeat(3) { limiter.recordLoginFailure("Anna@Example.com") }

        assertThrows(RateLimitedException::class.java) { limiter.checkLogin(IP, "anna@example.com") }
    }

    @Test
    fun `a successful sign-in forgets the failures before it`() {
        repeat(2) { limiter.recordLoginFailure("anna@example.com") }
        limiter.clearLoginFailures("anna@example.com")
        repeat(2) { limiter.recordLoginFailure("anna@example.com") }

        assertDoesNotThrow { limiter.checkLogin(IP, "anna@example.com") }
    }

    @Test
    fun `one address may sign up so many times in the window`() {
        repeat(2) { assertDoesNotThrow { limiter.checkSignup(IP) } }

        assertThrows(RateLimitedException::class.java) { limiter.checkSignup(IP) }
    }

    @Test
    fun `one mailbox gets so many reset or confirmation mails in the window, whoever asks`() {
        limiter.checkMail(IP, "anna@example.com")
        limiter.checkMail(OTHER_IP, "ANNA@example.com")

        assertThrows(RateLimitedException::class.java) { limiter.checkMail("10.0.0.3", "anna@example.com") }
        assertDoesNotThrow { limiter.checkMail("10.0.0.3", "bella@example.com") }
    }

    @Test
    fun `one address may ask for so many mails in the window, whatever the mailbox`() {
        repeat(4) { i -> limiter.checkMail(IP, "user$i@example.com") }

        assertThrows(RateLimitedException::class.java) { limiter.checkMail(IP, "user9@example.com") }
    }

    @Test
    fun `switched off, nothing is ever refused`() {
        val off = AuthRateLimiter(stringRedisTemplate, properties.copy(enabled = false))

        repeat(20) { off.checkLogin(IP, "anna@example.com") }
        repeat(20) { off.recordLoginFailure("anna@example.com") }

        assertDoesNotThrow { off.checkLogin(IP, "anna@example.com") }
    }

    @Test
    fun `the 429 tells the client when to come back`() {
        val response = ControllerAdvice(mock(StompPushes::class.java)).handleRestException(RateLimitedException(Duration.ofMinutes(15)))

        assertThat(response.statusCode).isEqualTo(HttpStatus.TOO_MANY_REQUESTS)
        assertThat(response.headers.getFirst("Retry-After")).isEqualTo("900")
    }

    private companion object {
        const val IP = "10.0.0.1"
        const val OTHER_IP = "10.0.0.2"
    }
}
