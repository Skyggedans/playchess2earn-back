package com.playchess2earn.chess.user

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/**
 * How often the unauthenticated account endpoints may be hit (EG-695).
 *
 * Every limit is a fixed window counted in Redis, shared by every replica.
 * Per address as well as per IP: the client IP is the first hop of
 * `X-Forwarded-For`, which a caller can forge, so the per-IP budgets only slow
 * a careless script, while the per-account and per-address ones hold whatever
 * the caller claims to be.
 */
@ConfigurationProperties(prefix = "auth.rate-limit")
data class AuthRateLimitProperties(
    /** The kill switch: the E2E stacks sign dozens of accounts in from one address. */
    val enabled: Boolean = true,
    /** Sign-in attempts, failed or not, from one IP in [loginWindow]. */
    val loginPerIp: Int = 30,
    val loginWindow: Duration = Duration.ofMinutes(10),
    /** Failed sign-ins of one account, from anywhere, before it is refused for the rest of [lockout]. */
    val failuresPerAccount: Int = 10,
    val lockout: Duration = Duration.ofMinutes(15),
    /** Sign-ups from one IP in [signupWindow]. */
    val signupPerIp: Int = 10,
    val signupWindow: Duration = Duration.ofHours(1),
    /** Reset and confirmation e-mails to one address in [mailWindow]: what keeps them from being a mail bomb. */
    val mailsPerAddress: Int = 3,
    /** Reset and confirmation requests from one IP in [mailWindow], whatever the address. */
    val mailsPerIp: Int = 20,
    val mailWindow: Duration = Duration.ofHours(1),
)
