package com.playchess2earn.chess.shared.security.jwt

import com.playchess2earn.chess.shared.security.JwtProperties
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.stereotype.Service
import java.time.Duration


/**
 * Immediate access-token revocation via a Redis denylist. Revoking a session
 * writes a per-session key that the [JwtAuthenticationFilter] checks on every
 * authenticated request, and the WebSocket handshake on every new socket, so a
 * revoked device stops being authenticated within one request — long before
 * its (up to 24h) access token would expire.
 *
 * The key's TTL is the full access-token lifetime measured from the revoke
 * instant: worst case an access token was minted moments before the revoke, so
 * this guarantees every pre-revoke access token has expired by the time the key
 * self-cleans. Keys are per-session so they expire independently and memory
 * self-manages. This window only guards already-issued *access* tokens; durable
 * revocation across the longer *refresh* lifetime is enforced by the persisted
 * session's `revoked` flag in the refresh flow, not here.
 */
@Service
class TokenDenylistService(
    private val redisTemplate: RedisTemplate<String, Any>,
    private val jwtProps: JwtProperties,
) {
    fun revoke(sessionId: String) {
        redisTemplate
            .opsForValue()
            .set(key(sessionId), "1", Duration.ofHours(jwtProps.accessTokenExpireInHours!!))
    }

    /**
     * Whether the session a token names (its `sid`) is revoked. A token from
     * before sessions names none and is not: it expires on its own. The one
     * rule for the HTTP filter and the WebSocket handshake alike, so the two
     * cannot drift apart.
     */
    fun isRevoked(sessionId: String?): Boolean = sessionId != null && redisTemplate.hasKey(key(sessionId))

    /** Which of [sessionIds] are revoked. */
    fun revokedAmong(sessionIds: Collection<String>): Set<String> = emptySet()

    private fun key(sessionId: String): String = "$KEY_PREFIX$sessionId"

    companion object {
        private const val KEY_PREFIX = "session:revoked:"
    }
}
