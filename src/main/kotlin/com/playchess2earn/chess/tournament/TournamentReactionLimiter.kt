package com.playchess2earn.chess.tournament

import com.playchess2earn.chess.shared.redis.incrementInWindow
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.stereotype.Component
import java.time.Duration

/**
 * How many reactions one person may send (EG-742).
 *
 * On Redis for the reason the chat limiter is: a per-process counter limits
 * nothing once there is a second node. **Fails open** — a reaction is worth
 * nothing, and a cache that is down should not make the page feel broken.
 */
@Component
class TournamentReactionLimiter(
    private val redis: StringRedisTemplate,
) {
    /** Charges one reaction to [userId] and says whether it may go out. */
    fun allows(userId: Long): Boolean =
        try {
            (redis.incrementInWindow("tournament:react:$userId", WINDOW) ?: 1L) <= PER_WINDOW
        } catch (_: Exception) {
            true
        }

    private companion object {
        /** Eight in ten seconds: a burst of delight fits, a held-down key does not. */
        const val PER_WINDOW = 8L
        val WINDOW: Duration = Duration.ofSeconds(10)
    }
}
