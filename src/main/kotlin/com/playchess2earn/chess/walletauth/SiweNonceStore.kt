package com.playchess2earn.chess.walletauth

import org.springframework.data.redis.core.RedisTemplate
import org.springframework.stereotype.Service
import java.time.Duration

/**
 * Outstanding sign-in challenges, in Redis.
 *
 * Not in-memory: the app runs with `deploy.replicas` behind Traefik, so a
 * challenge issued by one replica is verified by another whenever the sticky
 * cookie is not yet set -- which is exactly the case for a first-time visitor.
 * Not the `tokens` table either: its `user_id` is non-null, and a sign-UP
 * challenge has no user yet.
 *
 * The VALUE is the whole minted message, so verification compares against the
 * exact bytes we issued instead of parsing anything a caller sent.
 */
@Service
class SiweNonceStore(
    private val redisTemplate: RedisTemplate<String, Any>,
    private val properties: WalletAuthProperties,
) {
    fun issue(
        nonce: String,
        message: String,
    ) {
        redisTemplate.opsForValue().set(key(nonce), message, properties.nonceTtl)
    }

    /**
     * Takes the challenge, atomically.
     *
     * `GETDEL` is what makes a challenge single-use: of two concurrent verifies
     * exactly one gets the message and the other gets null. Used, expired and
     * never-issued all return null on purpose -- distinguishing them would tell a
     * guesser which guess was close.
     */
    fun consume(nonce: String): String? = redisTemplate.opsForValue().getAndDelete(key(nonce)) as? String

    /**
     * Whether this caller may mint another challenge.
     *
     * Without it `/auth/wallet/nonce` is an unauthenticated write into Redis
     * that anyone can drive as fast as they like.
     */
    fun allowIssue(clientKey: String): Boolean {
        val key = "$RATE_PREFIX$clientKey"
        val count = redisTemplate.opsForValue().increment(key) ?: return true

        if (count == 1L) {
            redisTemplate.expire(key, Duration.ofHours(1))
        }

        return count <= properties.nonceRateLimit
    }

    private fun key(nonce: String): String = "$KEY_PREFIX$nonce"

    private companion object {
        const val KEY_PREFIX = "siwe:nonce:"
        const val RATE_PREFIX = "siwe:issue:"
    }
}
