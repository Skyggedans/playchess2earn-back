package com.playchess2earn.chess.clienterror

import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.stereotype.Component
import java.time.Duration

/**
 * The intake budget: so many reports per minute per caller, and so many for
 * the whole platform.
 *
 * On Redis for the reason `ChatRateLimiter` is: with more than one replica a
 * per-process counter limits nothing. Two budgets because the per-caller key
 * is weak on purpose — anonymous callers are keyed on the first
 * `X-Forwarded-For` hop, which the caller chose — so the global one is what
 * bounds the insert rate against somebody rotating addresses.
 *
 * **Fails open.** If Redis cannot answer, every batch is allowed. The channel
 * whose job is to report outages must not fall silent during one; the DB
 * write behind it has its own retention, and the body-size filter still
 * holds.
 */
@Component
class ClientErrorRateLimiter(
    private val redis: StringRedisTemplate,
    private val props: ClientErrorProperties,
) {
    /**
     * Charge [count] reports against [key]'s budget and the global one, and
     * say whether the batch may land.
     *
     * INCR by the batch size rather than once per report: a batch is one
     * request, and one round trip is what it should cost. The window starts on
     * the hit that created the key, which INCR reveals by answering exactly
     * the delta — checking for `1` here, as the chat limiter does for its
     * single increments, would never set the TTL and lock the caller out for
     * good after one minute's worth.
     */
    fun allow(
        key: String,
        count: Int,
    ): Boolean {
        if (count <= 0) return true

        return try {
            charge("clienterror:rate:$key", count) <= props.maxPerMinute &&
                charge("clienterror:rate:global", count) <= props.globalMaxPerMinute
        } catch (_: Exception) {
            // Fail open: see the class doc.
            true
        }
    }

    private fun charge(
        redisKey: String,
        count: Int,
    ): Long {
        val delta = count.toLong()
        val total = redis.opsForValue().increment(redisKey, delta) ?: delta

        if (total == delta) redis.expire(redisKey, WINDOW)

        return total
    }

    private companion object {
        val WINDOW: Duration = Duration.ofMinutes(1)
    }
}
