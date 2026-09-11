package com.playchess2earn.chess.puzzle

import com.playchess2earn.chess.shared.config.RedisConfig
import org.springframework.cache.annotation.Cacheable
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * Which modes are busy enough to wear the 🔥 badge, cached for everyone.
 *
 * Measured rather than configured. The badge is a claim about what other
 * players are doing, and on a page that takes deposits a hard-coded "popular"
 * would be the invented activity the hub otherwise refuses to show. It counts
 * **seated players** over the leaderboard's week, not sessions — by sessions a
 * solo mode wins by construction, since every Rush run is its own session.
 *
 * Its own bean for the same reason [PuzzleLeaderboardCache] is: the cache
 * advice is proxy-based and a `@Cacheable` called from inside
 * [PuzzleQueryService] would never reach it.
 *
 * One thing keeps Redis honest. The result is built as a concrete
 * `LinkedHashSet`, empty or not: the cache mapper writes with default typing,
 * so whatever class the set happens to be is stamped into the entry —
 * `setOf(x)` is a `Collections$SingletonSet` and `emptySet()` is
 * `kotlin.collections.EmptySet`, both readable today only because the Kotlin
 * module knows them, and an entry written under such a name outlives the JVM
 * that wrote it. A `LinkedHashSet` is the one plain JDK class every reader
 * agrees on; `RedisMapperRoundtripTest` pins the round trip. An empty week is
 * cached like any other: until paid modes are on it is the only answer there
 * is, and `/puzzles/modes` is public, so skipping it would run the week's
 * aggregate for every anonymous visitor. The TTL lives with the cache manager
 * in [RedisConfig].
 */
@Service
class PuzzlePopularityCache(
    private val leaderboardRepository: PuzzleLeaderboardRepository,
) {
    @Cacheable(value = [RedisConfig.CACHE_PUZZLE_POPULAR], key = "'modes'")
    @Transactional(readOnly = true)
    fun popularModes(): Set<PuzzleMode> =
        leaderboardRepository
            .countSeatedByMode(PuzzleLeaderboardCache.LEADERBOARD_DAYS)
            .filter { it.players >= POPULAR_MIN_PLAYERS }
            .sortedByDescending { it.players }
            // `firstOrNull`, not `valueOf`: a mode renamed or retired in Kotlin
            // still has rows in the table, and must not take the hub down.
            .mapNotNull { row -> PuzzleMode.entries.firstOrNull { it.name == row.mode } }
            .take(POPULAR_MODES)
            .toCollection(LinkedHashSet())

    companion object {
        /** How many modes may be popular at once — the mockup lights two. */
        const val POPULAR_MODES = 2

        /**
         * Seated players a mode needs in the week before it counts. One dev
         * session, or a single pair of friends, must not light the badge.
         */
        const val POPULAR_MIN_PLAYERS = 10L
    }
}
