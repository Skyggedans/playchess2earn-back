package com.playchess2earn.chess.bot

import org.springframework.data.redis.core.RedisTemplate
import org.springframework.stereotype.Component
import java.time.Duration

/**
 * One holder per bot action across the replicas (EG-882): a turn played, an
 * offer answered, a game being opened. A claim lapses on its own, so a
 * replica that dies holding one costs a few seconds, never the game.
 */
interface BotClaims {
    /** True when this caller now holds [key], for at most [ttl]. */
    fun claim(
        key: String,
        ttl: Duration,
    ): Boolean

    fun release(key: String)
}

/** [BotClaims] as Redis `SET NX` with a TTL, the game sweeps' own claim. */
@Component
class RedisBotClaims(
    private val redisTemplate: RedisTemplate<String, Any>,
) : BotClaims {
    override fun claim(
        key: String,
        ttl: Duration,
    ): Boolean = redisTemplate.opsForValue().setIfAbsent(key, "1", ttl) == true

    override fun release(key: String) {
        val _ = redisTemplate.delete(key)
    }
}
