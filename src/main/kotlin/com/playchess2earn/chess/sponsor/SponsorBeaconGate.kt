package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.shared.redis.incrementInWindow
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.stereotype.Component
import java.time.Duration

/**
 * The two Redis questions the sponsor beacon asks: may this batch land, and
 * has this viewer already been counted on this placement lately.
 *
 * On Redis for the reason `ClientErrorRateLimiter` is: with more than one
 * replica a per-process counter limits nothing and remembers nothing.
 *
 * The budget **fails open** — a Redis outage must not stop the page — but the
 * repeat filter **fails closed**: a beacon whose repeat cannot be ruled out is
 * not counted, because a brand is better served by an undercount than by an
 * outage that quietly turns every reload into an impression.
 */
@Component
class SponsorBeaconGate(
    private val redis: StringRedisTemplate,
    private val properties: SponsorProperties,
) {
    /** Charges [count] beacons to [viewer] and to everybody, per minute. */
    fun allow(
        viewer: String,
        count: Int,
    ): Boolean {
        if (count <= 0) return true

        return try {
            charge("$RATE_PREFIX$viewer", count) <= properties.beaconMaxPerMinute &&
                charge("${RATE_PREFIX}global", count) <= properties.beaconGlobalMaxPerMinute
        } catch (_: Exception) {
            // Fail open: see the class doc.
            true
        }
    }

    /**
     * True the first time [key] is seen inside the repeat window, false for a
     * repeat — and false when Redis cannot say (see the class doc).
     */
    fun firstSighting(key: String): Boolean =
        try {
            redis.opsForValue().setIfAbsent("$SEEN_PREFIX$key", "1", Duration.ofMinutes(properties.beaconRepeatWindowMinutes)) == true
        } catch (_: Exception) {
            false
        }

    private fun charge(
        redisKey: String,
        count: Int,
    ): Long {
        val delta = count.toLong()

        return redis.incrementInWindow(redisKey, WINDOW, delta) ?: delta
    }

    private companion object {
        const val RATE_PREFIX = "sponsor:beacon:rate:"
        const val SEEN_PREFIX = "sponsor:beacon:seen:"
        val WINDOW: Duration = Duration.ofMinutes(1)
    }
}
