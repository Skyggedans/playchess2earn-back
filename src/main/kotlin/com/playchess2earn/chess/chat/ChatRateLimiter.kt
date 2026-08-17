package com.playchess2earn.chess.chat

import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.stereotype.Component
import java.security.MessageDigest
import java.time.Duration

/** Why a post was refused, or [ALLOWED] if it was not. */
enum class ChatRateVerdict {
    ALLOWED,

    /** Too many messages inside the window. */
    TOO_MANY,

    /** Two messages closer together than the floor allows. */
    TOO_FAST,

    /** The same text, from the same person, again. */
    DUPLICATE,
}

/**
 * Flood control for chat, counted per user across every room.
 *
 * On Redis rather than in memory for one reason: the broker can be switched to
 * an Artemis relay and the app run on more than one node, at which point a
 * per-process counter limits nothing. Redis is already wired for caching and
 * the matchmaking cooldown.
 *
 * **Fails open.** If Redis cannot answer, every check allows the message. A
 * chat room going silent because a cache is down is a worse outcome than a
 * flood window during an outage — the opposite trade to the one a payout path
 * should make.
 */
@Component
class ChatRateLimiter(
    private val redis: StringRedisTemplate,
    private val props: ChatLimitsProperties,
) {
    /**
     * Charge one message against [userId]'s budget and say whether it may pass.
     *
     * The three checks are ordered cheapest-truth-first: the window is what a
     * flooder actually exceeds, the interval catches a burst that fits inside
     * the window, and the duplicate check catches the same line pasted twice.
     */
    fun check(
        userId: Long,
        content: String,
    ): ChatRateVerdict {
        if (!props.enabled) return ChatRateVerdict.ALLOWED

        return try {
            val windowKey = "chat:rate:$userId"
            val count = redis.opsForValue().increment(windowKey) ?: 1L

            if (count == 1L) redis.expire(windowKey, props.window)

            when {
                count > props.messagesPerWindow -> ChatRateVerdict.TOO_MANY
                !claim("chat:last:$userId", props.minInterval) -> ChatRateVerdict.TOO_FAST
                !claim("chat:dup:$userId:${sha1(content)}", props.duplicateWindow) -> ChatRateVerdict.DUPLICATE
                else -> ChatRateVerdict.ALLOWED
            }
        } catch (_: Exception) {
            // Fail open: see the class doc.
            ChatRateVerdict.ALLOWED
        }
    }

    /**
     * Charge one report against [userId]'s hourly budget.
     *
     * A separate budget from messages: reporting three people in a row is
     * normal after one nasty exchange, and should not cost somebody their
     * voice.
     */
    fun checkReport(userId: Long): Boolean {
        if (!props.enabled) return true

        return try {
            val key = "chat:report:$userId"
            val count = redis.opsForValue().increment(key) ?: 1L

            if (count == 1L) redis.expire(key, Duration.ofHours(1))

            count <= props.reportsPerHour
        } catch (_: Exception) {
            true
        }
    }

    /** Take [key] for [ttl] if nobody holds it; false means somebody does. */
    private fun claim(
        key: String,
        ttl: Duration,
    ): Boolean = redis.opsForValue().setIfAbsent(key, "1", ttl) == true

    private fun sha1(text: String): String =
        MessageDigest
            .getInstance("SHA-1")
            .digest(text.toByteArray())
            .joinToString("") { "%02x".format(it) }
}
