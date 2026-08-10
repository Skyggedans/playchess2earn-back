package com.playchess2earn.chess.lobby

import org.redisson.api.RedissonClient
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.stereotype.Service
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.roundToInt

/** A seek waiting in a pool: who is queued, and at what rating. */
data class MatchmakingOpenSeek(
    val seekId: String,
    val rating: Int,
)

/**
 * What a seating attempt decided.
 *
 * [claimedSeekId] is a waiting seek that has just been paired and must leave the
 * queue; [openedSeekId] is the caller's own seek, which joins the queue when no
 * partner was found. Exactly one of them is set in practice — a pairing claims,
 * a miss opens.
 */
data class MatchmakingSeatOutcome<T>(
    val value: T? = null,
    val claimedSeekId: String? = null,
    val openedSeekId: String? = null,
)

/**
 * The pairing queue for ordinary games.
 *
 * The project had no such thing: `lobby` is a manual seek board — it persists
 * `ratingRangeMin/Max` and never reads them — so a player who wanted a game had
 * to read a table and pick a stranger by hand. This is the engine behind the
 * "Searching for an opponent…" screen.
 *
 * One sorted set per pool (variant × time control × stake × recordability),
 * scored by the seeker's rating in that category, so finding the nearest-rated
 * partner is a range read rather than a scan. Redis because the app runs behind
 * a load balancer, and a Redisson lock around the read-modify-write so two nodes
 * cannot pair the same waiting seek with two different arrivals.
 *
 * The queue holds seek ids only. The seeks themselves — who, what terms, since
 * when — live beside it under [MatchmakingService]'s keys, so the queue stays a
 * pure index and can be rebuilt from them.
 */
@Service
class MatchmakingQueueService(
    private val redisTemplate: RedisTemplate<String, Any>,
    private val redissonClient: RedissonClient,
) {
    /**
     * Runs [seat] against the seeks waiting in [pool], under the pool lock.
     *
     * [seat] is handed the nearest-rated acceptable seek, or null when there is
     * none. Whatever it claims leaves the queue and whatever it opens joins it —
     * doing the pairing decision and the enqueue in one locked step is what stops
     * the same waiting player being paired twice.
     *
     * [accepts] filters candidates before the nearest is chosen: it is where "not
     * myself" and "not someone I just declined" live, and it runs inside the lock
     * so those checks cannot be raced either.
     */
    fun <T> withOpenSeek(
        pool: String,
        rating: Int,
        band: Int,
        accepts: (MatchmakingOpenSeek) -> Boolean = { true },
        seat: (MatchmakingOpenSeek?) -> MatchmakingSeatOutcome<T>,
    ): T? {
        val key = queueKey(pool)
        val lock = redissonClient.getLock("$LOCK_PREFIX$pool")

        if (!lock.tryLock(LOCK_WAIT_SECONDS, LOCK_LEASE_SECONDS, TimeUnit.SECONDS)) {
            return null
        }

        return try {
            val outcome = seat(nearest(key, rating, band, accepts))

            outcome.claimedSeekId?.let { redisTemplate.opsForZSet().remove(key, it) }

            outcome.openedSeekId?.let {
                redisTemplate.opsForZSet().add(key, it, rating.toDouble())
                redisTemplate.expire(key, QUEUE_TTL_MINUTES, TimeUnit.MINUTES)
            }

            outcome.value
        } finally {
            if (lock.isHeldByCurrentThread) lock.unlock()
        }
    }

    /** Puts a seek back in [pool] after a pairing failed to confirm. */
    fun reopen(
        pool: String,
        seekId: String,
        rating: Int,
    ) {
        redisTemplate.opsForZSet().add(queueKey(pool), seekId, rating.toDouble())
        redisTemplate.expire(queueKey(pool), QUEUE_TTL_MINUTES, TimeUnit.MINUTES)
    }

    /** Withdraws a seek whose owner cancelled or timed out. */
    fun withdraw(
        pool: String,
        seekId: String,
    ) {
        redisTemplate.opsForZSet().remove(queueKey(pool), seekId)
    }

    /** How many players are searching in [pool] — the "N searching" figure. */
    fun waitingCount(pool: String): Long = redisTemplate.opsForZSet().size(queueKey(pool)) ?: 0

    /**
     * Records how long a pairing took, for the "avg wait" figure on the searching
     * screen.
     *
     * A capped list rather than a running mean: the pool's liquidity changes
     * through the day, and an all-time average would keep quoting last night's
     * wait at breakfast.
     */
    fun recordWait(
        pool: String,
        seconds: Long,
        samples: Long,
    ) {
        val key = waitKey(pool)

        redisTemplate.opsForList().leftPush(key, seconds.toString())
        redisTemplate.opsForList().trim(key, 0, samples - 1)
        redisTemplate.expire(key, WAIT_TTL_HOURS, TimeUnit.HOURS)
    }

    /** Mean of the recent waits in [pool], or null while nothing has paired yet. */
    fun averageWaitSeconds(pool: String): Int? {
        val samples =
            redisTemplate
                .opsForList()
                .range(waitKey(pool), 0, -1)
                .orEmpty()
                .mapNotNull { it.toString().toLongOrNull() }

        if (samples.isEmpty()) return null

        return samples.average().roundToInt()
    }

    /**
     * The nearest-rated acceptable seek inside the band.
     *
     * Widening outward from the seeker's own rating rather than taking the head
     * of the queue is what makes this a fair pairing instead of a lottery.
     */
    private fun nearest(
        key: String,
        rating: Int,
        band: Int,
        accepts: (MatchmakingOpenSeek) -> Boolean,
    ): MatchmakingOpenSeek? =
        all(key)
            .filter { abs(it.rating - rating) <= band }
            .filter(accepts)
            .minByOrNull { abs(it.rating - rating) }

    private fun all(key: String): List<MatchmakingOpenSeek> =
        redisTemplate
            .opsForZSet()
            .rangeWithScores(key, 0, -1)
            .orEmpty()
            .mapNotNull { tuple ->
                val seekId = tuple.value?.toString() ?: return@mapNotNull null
                val score = tuple.score ?: return@mapNotNull null

                MatchmakingOpenSeek(seekId, score.toInt())
            }

    private fun queueKey(pool: String) = "$QUEUE_KEY_PREFIX$pool"

    private fun waitKey(pool: String) = "$WAIT_KEY_PREFIX$pool"

    companion object {
        private const val QUEUE_KEY_PREFIX = "mm:queue:"
        private const val LOCK_PREFIX = "mm:queue:lock:"
        private const val WAIT_KEY_PREFIX = "mm:wait:"

        private const val LOCK_WAIT_SECONDS = 3L
        private const val LOCK_LEASE_SECONDS = 5L
        private const val QUEUE_TTL_MINUTES = 30L
        private const val WAIT_TTL_HOURS = 6L
    }
}
