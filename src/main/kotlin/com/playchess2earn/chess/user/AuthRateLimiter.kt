package com.playchess2earn.chess.user

import com.playchess2earn.chess.shared.exception.RateLimitedException
import com.playchess2earn.chess.shared.redis.incrementInWindow
import org.slf4j.LoggerFactory
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.stereotype.Component
import java.time.Duration

/**
 * Budgets for sign-in, sign-up and the account e-mails (EG-695).
 *
 * Nothing limited them: a script could try passwords against one account for
 * as long as it liked, sign up without end, and have the reset form mail any
 * address over and over. Each check charges its counters and throws a
 * [RateLimitedException] once one is over its budget.
 *
 * **Fails open.** If Redis cannot answer, every check passes: locking every
 * player out of their account because a cache is down is the worse outcome,
 * and the password check behind it still stands.
 */
@Component
class AuthRateLimiter(
    private val redis: StringRedisTemplate,
    private val properties: AuthRateLimitProperties,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * Charges a sign-in attempt to [ip], and refuses it when that address is
     * over its budget or [username] has failed too often lately -- from
     * anywhere, so spreading the guesses over many addresses buys nothing.
     */
    fun checkLogin(
        ip: String,
        username: String,
    ) {
        if (!properties.enabled) return

        failOpen {
            charge("auth:login:ip:$ip", properties.loginPerIp, properties.loginWindow)

            val failures = redis.opsForValue().get(failuresKey(username))?.toLongOrNull() ?: 0

            if (failures >= properties.failuresPerAccount) throw RateLimitedException(properties.lockout)
        }
    }

    /** One more failed sign-in of [username]; the count lapses [AuthRateLimitProperties.lockout] after the first. */
    fun recordLoginFailure(username: String) {
        if (!properties.enabled) return

        failOpen { val _ = redis.incrementInWindow(failuresKey(username), properties.lockout) }
    }

    /** A successful sign-in: the owner got in, so the failures before it are forgotten. */
    fun clearLoginFailures(username: String) {
        if (!properties.enabled) return

        failOpen { val _ = redis.delete(failuresKey(username)) }
    }

    fun checkSignup(ip: String) {
        if (!properties.enabled) return

        failOpen { charge("auth:signup:ip:$ip", properties.signupPerIp, properties.signupWindow) }
    }

    /** A reset or confirmation mail to [email], asked for from [ip]. */
    fun checkMail(
        ip: String,
        email: String,
    ) {
        if (!properties.enabled) return

        failOpen {
            charge("auth:mail:ip:$ip", properties.mailsPerIp, properties.mailWindow)
            charge("auth:mail:to:${normalized(email)}", properties.mailsPerAddress, properties.mailWindow)
        }
    }

    private fun charge(
        key: String,
        budget: Int,
        window: Duration,
    ) {
        val count = redis.incrementInWindow(key, window) ?: return

        if (count > budget) throw RateLimitedException(window)
    }

    private fun failuresKey(username: String): String = "auth:login:failed:${normalized(username)}"

    /** Sign-in finds an account by its address in any case, so the budget is case-blind too. */
    private fun normalized(address: String): String = address.trim().lowercase()

    private fun failOpen(block: () -> Unit) {
        try {
            block()
        } catch (refused: RateLimitedException) {
            throw refused
        } catch (e: Exception) {
            log.warn("Auth rate limit skipped: Redis did not answer", e)
        }
    }
}
