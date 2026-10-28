package com.playchess2earn.chess.puzzle

import org.redisson.api.RedissonClient
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.stereotype.Service
import java.math.BigDecimal
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/** An open table: a session waiting for the rest of its field. */
data class PuzzleOpenSeat(
    val sessionId: String,
    val rating: Int,
)

/**
 * Matchmaking for the modes that need more than one player.
 *
 * This is the piece the project did not have: `lobby` is a manual seek board —
 * it persists `ratingRangeMin/Max` but never reads them — so there was no
 * pairing engine to reuse. Duel is the simplest possible pairing (two seats,
 * symmetric, one puzzle), which makes it the right place to build the primitive
 * Race and Tournament then fill with more seats.
 *
 * The queue holds **sessions**, not players. That matters: a waiting player has
 * already staked, and escrow needs something to be escrowed against, so the
 * first arrival opens a session and the next one joins it rather than two
 * strangers being merged after the fact.
 *
 * One sorted set per (mode, stake), scored by the opener's puzzle rating, so
 * finding the nearest-rated table is a range read rather than a scan. Redis
 * because the app runs behind a load balancer, and a Redisson lock around the
 * read-modify-write so two nodes cannot seat two players into the last seat.
 */
@Service
class PuzzleQueueService(
    private val redisTemplate: RedisTemplate<String, Any>,
    private val redissonClient: RedissonClient,
) {
    /**
     * Runs [seat] against the open tables for (mode, stake) under the queue lock.
     *
     * [seat] is handed the nearest-rated open table, or null when there is none;
     * whatever session id it returns is left in the queue as the new open table,
     * and returning null leaves the queue untouched. Doing the pairing decision
     * and the enqueue in one locked step is what stops the same seat being sold
     * twice.
     *
     * [preferred] asks for one particular table — the card the player tapped —
     * and narrows the choice to it rather than widening from it: either that
     * table is still queued and in band, or nothing is offered at all.
     */
    fun <T> withOpenTable(
        mode: PuzzleMode,
        stake: BigDecimal,
        rating: Int,
        band: Int,
        preferred: String? = null,
        seat: (PuzzleOpenSeat?) -> PuzzleSeatOutcome<T>,
    ): T? {
        val key = queueKey(mode, stake)
        val lock = redissonClient.getLock("$LOCK_PREFIX${mode.name}:${stake.toPlainString()}")

        if (!lock.tryLock(LOCK_WAIT_SECONDS, LOCK_LEASE_SECONDS, TimeUnit.SECONDS)) {
            return null
        }

        return try {
            val outcome = seat(nearest(key, rating, band, preferred))

            outcome.claimedSessionId?.let { redisTemplate.opsForZSet().remove(key, it) }

            outcome.openedSessionId?.let {
                redisTemplate.opsForZSet().add(key, it, rating.toDouble())
                redisTemplate.expire(key, QUEUE_TTL_MINUTES, TimeUnit.MINUTES)
            }

            outcome.value
        } finally {
            if (lock.isHeldByCurrentThread) lock.unlock()
        }
    }

    /** Withdraws a table whose opener gave up or timed out. */
    fun withdraw(
        mode: PuzzleMode,
        stake: BigDecimal,
        sessionId: String,
    ) {
        redisTemplate.opsForZSet().remove(queueKey(mode, stake), sessionId)
    }

    /** How many tables are open at one stake — the "live now" counts. */
    fun openSeatCount(
        mode: PuzzleMode,
        stake: BigDecimal,
    ): Long = redisTemplate.opsForZSet().size(queueKey(mode, stake)) ?: 0

    /** Every open table at one stake, nearest-rated first from [rating]. */
    fun openSeats(
        mode: PuzzleMode,
        stake: BigDecimal,
        rating: Int,
    ): List<PuzzleOpenSeat> = all(queueKey(mode, stake)).sortedBy { abs(it.rating - rating) }

    /**
     * The nearest-rated open table inside the band, or [preferred] itself.
     *
     * Widening outward from the seeker's own rating rather than taking the head
     * of the queue is what makes a duel a fair pairing instead of a lottery.
     * A [preferred] table skips the widening and keeps only the band: the player
     * read that card and is owed that table or a refusal, not a substitute.
     */
    private fun nearest(
        key: String,
        rating: Int,
        band: Int,
        preferred: String? = null,
    ): PuzzleOpenSeat? =
        all(key)
            .filter { abs(it.rating - rating) <= band }
            .let { inBand ->
                if (preferred == null) {
                    inBand.minByOrNull { abs(it.rating - rating) }
                } else {
                    inBand.firstOrNull { it.sessionId == preferred }
                }
            }

    private fun all(key: String): List<PuzzleOpenSeat> =
        redisTemplate
            .opsForZSet()
            .rangeWithScores(key, 0, -1)
            .orEmpty()
            .mapNotNull { tuple ->
                val sessionId = tuple.value?.toString() ?: return@mapNotNull null
                val score = tuple.score ?: return@mapNotNull null

                PuzzleOpenSeat(sessionId, score.toInt())
            }

    private fun queueKey(
        mode: PuzzleMode,
        stake: BigDecimal,
    ) = "$QUEUE_KEY_PREFIX${mode.name}:${stake.toPlainString()}"

    companion object {
        private const val QUEUE_KEY_PREFIX = "puzzle:queue:"
        private const val LOCK_PREFIX = "puzzle:queue:lock:"

        private const val LOCK_WAIT_SECONDS = 3L
        private const val LOCK_LEASE_SECONDS = 5L
        private const val QUEUE_TTL_MINUTES = 10L
    }
}

/**
 * What a seating attempt decided.
 *
 * [claimedSessionId] is a table that is now full and must leave the queue;
 * [openedSessionId] is a table that is now waiting and must join it. A join that
 * fills only some of a larger field sets both — it claims nothing and re-opens
 * the same table.
 */
data class PuzzleSeatOutcome<T>(
    val value: T?,
    val claimedSessionId: String? = null,
    val openedSessionId: String? = null,
)
