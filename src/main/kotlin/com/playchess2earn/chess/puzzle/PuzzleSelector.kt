package com.playchess2earn.chess.puzzle

import org.springframework.data.redis.core.RedisTemplate
import org.springframework.stereotype.Component
import java.security.SecureRandom

/**
 * Picks the next puzzles for a user: in their rating band, and never one they
 * have been served before.
 *
 * "Never served before" is enforced twice on purpose. A capped Redis sorted set
 * per user is the fast path, but it is a *freshness heuristic* — a cache flush
 * would let a known position come back around, and a re-served puzzle is a
 * rating farm (solve it in a second tab, then submit the answer instantly).
 * The authoritative check is the `(user_id, puzzle_id)` index on
 * `puzzle_attempts`, run once over the over-fetched candidate ids.
 */
@Component
class PuzzleSelector(
    private val puzzleRepository: PuzzleRepository,
    private val attemptRepository: PuzzleAttemptRepository,
    private val redisTemplate: RedisTemplate<String, Any>,
    private val properties: PuzzleProperties,
) {
    private val random = SecureRandom()

    /**
     * Up to [count] unseen puzzles for [userId] around [rating]. May return
     * fewer — or, at the very edge of an exhausted bank, none — and the caller
     * must cope rather than assume a full page.
     */
    fun pick(
        userId: Long,
        rating: Int,
        count: Int,
    ): List<Puzzle> {
        require(count > 0) { "count must be positive" }

        val band = band(rating)
        val wanted = count * properties.overfetchFactor
        val seen = seenIds(userId)

        val candidates =
            fetch(band, wanted)
                .filter { it.id != null && it.id !in seen }

        if (candidates.isEmpty()) {
            return emptyList()
        }

        val alreadyAttempted =
            attemptRepository
                .findSeenPuzzleIds(userId, candidates.mapNotNull { it.id })
                .toSet()

        return candidates
            .filter { it.id !in alreadyAttempted }
            .take(count)
    }

    /**
     * One puzzle nobody in [userIds] has seen.
     *
     * A duel or a race is only fair if everyone gets the *same* position, and
     * only honest if it is new to all of them — a player who has solved it
     * before would win on recall rather than on tactics.
     */
    fun pickShared(userIds: List<Long>, rating: Int, attempts: Int = 5): Puzzle? {
        require(userIds.isNotEmpty()) { "A shared pick needs at least one player" }

        val band = band(rating)

        return (0 until attempts)
            .asSequence()
            .flatMap { fetch(band, properties.overfetchFactor).asSequence() }
            .distinctBy { it.id }
            .firstOrNull { puzzle ->
                val id = puzzle.id ?: return@firstOrNull false

                userIds.none { attemptRepository.findSeenPuzzleIds(it, listOf(id)).isNotEmpty() }
            }
    }

    /** Records that [puzzle] was served, so the fast path skips it next time. */
    fun markServed(
        userId: Long,
        puzzle: Puzzle,
        servedAtMillis: Long,
    ) {
        val id = puzzle.id ?: return
        val key = seenKey(userId)
        val zset = redisTemplate.opsForZSet()

        zset.add(key, id.toString(), servedAtMillis.toDouble())

        // Keep only the most recent [seenCap] ids: the set exists to stop
        // repeats inside a play session, not to be a second copy of the
        // attempts table.
        val size = zset.size(key) ?: 0

        if (size > properties.seenCap) {
            zset.removeRange(key, 0, size - properties.seenCap - 1)
        }

        redisTemplate.expire(key, properties.seenTtl)
    }

    /** The rating band, clamped so a beginner or an expert still gets puzzles. */
    fun band(rating: Int): IntRange {
        val low = (rating - properties.ratingBand).coerceAtLeast(properties.minRating)
        val high = (rating + properties.ratingBand).coerceAtMost(properties.maxRating)

        return if (low <= high) low..high else properties.minRating..properties.maxRating
    }

    /**
     * Seeks into `(rating, sort_key)` from a random point. If the seek lands near
     * the end of the band it comes back short, so a second pass wraps to the
     * start rather than returning a thin page.
     */
    private fun fetch(
        band: IntRange,
        wanted: Int,
    ): List<Puzzle> {
        val fromKey = random.nextDouble()
        val head = puzzleRepository.findCandidates(band.first, band.last, fromKey, wanted)

        if (head.size >= wanted) {
            return head
        }

        val tail = puzzleRepository.findCandidates(band.first, band.last, 0.0, wanted - head.size)

        return (head + tail).distinctBy { it.id }
    }

    private fun seenIds(userId: Long): Set<Long> =
        redisTemplate
            .opsForZSet()
            .range(seenKey(userId), 0, -1)
            .orEmpty()
            .mapNotNull { it.toString().toLongOrNull() }
            .toSet()

    private fun seenKey(userId: Long) = "$SEEN_KEY_PREFIX$userId"

    companion object {
        private const val SEEN_KEY_PREFIX = "puzzle:seen:"
    }
}
