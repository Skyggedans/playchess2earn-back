package com.playchess2earn.chess.lobby

import org.springframework.data.redis.core.RedisTemplate
import org.springframework.stereotype.Component
import java.time.Duration
import java.time.Instant

/**
 * Where the in-flight pre-game state lives.
 *
 * All of it is Redis and all of it carries a TTL, because none of it is worth
 * keeping: a seek is meaningless once its owner's browser is gone, and a pairing
 * nobody confirmed is meaningless a few seconds after it was proposed. Keeping
 * it out of the database is also what lets the whole feature ship without a
 * migration — and what guarantees a crash cannot leave a half-made game row.
 *
 * Cross-node by construction: the app runs behind a load balancer, so a
 * JVM-local map would pair players only with whoever hit the same instance.
 */
@Component
class MatchmakingStore(
    private val redisTemplate: RedisTemplate<String, Any>,
) {
    fun saveSeek(
        seek: MatchmakingSeek,
        ttl: Duration,
    ) {
        redisTemplate.opsForValue().set(seekKey(seek.id), seek, ttl)
        redisTemplate.opsForValue().set(userSeekKey(seek.userId), seek.id, ttl)
    }

    fun seek(seekId: String): MatchmakingSeek? = redisTemplate.opsForValue().get(seekKey(seekId)) as? MatchmakingSeek

    fun seekOfUser(userId: Long): MatchmakingSeek? = (redisTemplate.opsForValue().get(userSeekKey(userId)) as? String)?.let { seek(it) }

    fun deleteSeek(seek: MatchmakingSeek) {
        redisTemplate.delete(seekKey(seek.id))
        redisTemplate.delete(userSeekKey(seek.userId))
    }

    /**
     * Records a pairing and points both players at it.
     *
     * The deadline goes into a sorted set rather than relying on the key's TTL:
     * an expiring key tells nobody, and an unconfirmed pairing has to actively
     * refund and re-queue both sides rather than just vanish.
     */
    fun savePairing(
        pairing: MatchmakingPairing,
        ttl: Duration,
    ) {
        redisTemplate.opsForValue().set(pairingKey(pairing.id), pairing, ttl)
        redisTemplate.opsForValue().set(userPairingKey(pairing.white.userId), pairing.id, ttl)
        redisTemplate.opsForValue().set(userPairingKey(pairing.black.userId), pairing.id, ttl)
        redisTemplate.opsForZSet().add(DEADLINES_KEY, pairing.id, pairing.expiresAtEpochMs.toDouble())
    }

    fun pairing(pairingId: String): MatchmakingPairing? = redisTemplate.opsForValue().get(pairingKey(pairingId)) as? MatchmakingPairing

    fun pairingOfUser(userId: Long): MatchmakingPairing? =
        (redisTemplate.opsForValue().get(userPairingKey(userId)) as? String)?.let { pairing(it) }

    fun deletePairing(pairing: MatchmakingPairing) {
        redisTemplate.delete(pairingKey(pairing.id))
        redisTemplate.delete(userPairingKey(pairing.white.userId))
        redisTemplate.delete(userPairingKey(pairing.black.userId))
        redisTemplate.opsForZSet().remove(DEADLINES_KEY, pairing.id)
    }

    /** Pairing ids whose confirmation window has run out, oldest first. */
    fun expiredPairings(now: Instant): List<String> =
        redisTemplate
            .opsForZSet()
            .rangeByScore(DEADLINES_KEY, 0.0, now.toEpochMilli().toDouble())
            .orEmpty()
            .map { it.toString() }

    /**
     * Keeps two players who just failed to confirm apart for a while.
     *
     * Symmetric by construction — the key is the ordered pair — so it does not
     * matter who declined. Same intent as the arena's rematch cooldown: without
     * it the engine re-proposes the pair instantly and the decline button does
     * nothing a player can perceive.
     */
    fun setCooldown(
        a: Long,
        b: Long,
        ttl: Duration,
    ) {
        redisTemplate.opsForValue().set(cooldownKey(a, b), "1", ttl)
    }

    fun onCooldown(
        a: Long,
        b: Long,
    ): Boolean = redisTemplate.hasKey(cooldownKey(a, b))

    /**
     * Keeps two players who just *played* apart for a while.
     *
     * A separate key from [setCooldown] on purpose. Sharing one would silently
     * make both policies `max(declineCooldown, repeatPairingCooldown)` and
     * couple two things that should stay independently tunable — a decline says
     * "not this opponent right now", this says "you two have just played".
     *
     * The point is not the annoyance of a repeat: automatic pairing that can
     * seat the same two accounts back to back is how a staked pool becomes a
     * private channel for moving money. Making that cost twenty minutes a board
     * removes the cheap version of it without anybody having to be caught.
     */
    fun setRepeatCooldown(
        a: Long,
        b: Long,
        ttl: Duration,
    ) {
        // Redis rejects a zero or negative expiry outright, so a duration meant
        // as "off" would throw here on the first pairing rather than quietly
        // doing nothing. Treat it as off, which is what anybody configuring it
        // that way meant.
        if (ttl.isZero || ttl.isNegative) return

        redisTemplate.opsForValue().set(repeatKey(a, b), "1", ttl)
    }

    fun onRepeatCooldown(
        a: Long,
        b: Long,
    ): Boolean = redisTemplate.hasKey(repeatKey(a, b))

    /**
     * Claims the right to expire one pairing.
     *
     * Deliberately never released — it TTLs out. The sweeper runs on every node
     * without a scheduler lock (a one-second tick that skips a beat is worse than
     * a duplicate attempt), so the claim is what makes the duplicate a no-op.
     * Same shape as the game timer's and the puzzle deadline's claims.
     */
    fun claimExpiry(pairingId: String): Boolean =
        redisTemplate
            .opsForValue()
            .setIfAbsent("$EXPIRY_LOCK_PREFIX$pairingId", "1", EXPIRY_LOCK_TTL) == true

    private fun seekKey(seekId: String) = "$SEEK_KEY_PREFIX$seekId"

    private fun userSeekKey(userId: Long) = "$USER_SEEK_KEY_PREFIX$userId"

    private fun pairingKey(pairingId: String) = "$PAIRING_KEY_PREFIX$pairingId"

    private fun userPairingKey(userId: Long) = "$USER_PAIRING_KEY_PREFIX$userId"

    private fun cooldownKey(
        a: Long,
        b: Long,
    ) = "$COOLDOWN_KEY_PREFIX${minOf(a, b)}:${maxOf(a, b)}"

    private fun repeatKey(
        a: Long,
        b: Long,
    ) = "$REPEAT_KEY_PREFIX${minOf(a, b)}:${maxOf(a, b)}"

    companion object {
        private const val SEEK_KEY_PREFIX = "mm:seek:"
        private const val USER_SEEK_KEY_PREFIX = "mm:user:seek:"
        private const val PAIRING_KEY_PREFIX = "mm:pairing:"
        private const val USER_PAIRING_KEY_PREFIX = "mm:user:pairing:"
        private const val COOLDOWN_KEY_PREFIX = "mm:cooldown:"
        private const val REPEAT_KEY_PREFIX = "mm:repeat:"
        private const val EXPIRY_LOCK_PREFIX = "mm:expiry:"
        private const val DEADLINES_KEY = "mm:deadlines"

        private val EXPIRY_LOCK_TTL: Duration = Duration.ofSeconds(30)
    }
}
