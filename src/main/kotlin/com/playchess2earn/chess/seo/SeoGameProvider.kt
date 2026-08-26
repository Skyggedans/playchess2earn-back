package com.playchess2earn.chess.seo

import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.chess.Speed
import java.math.BigDecimal
import java.time.Instant


/**
 * A game reduced to the primitives an SEO page renders. Carries only JDK types
 * and `shared.chess` enums (never `game`-module types such as `GameSide` /
 * `GameStatus`) so the `seo` module never depends on `game`; the implementing
 * adapter lives in `game`, which maps those types to primitives here.
 */
data class SeoGameSummary(
    val id: String,
    val whiteNickname: String?,
    val blackNickname: String?,
    /** `1-0`, `0-1`, `½-½`, or `*` for a game not yet concluded. */
    val resultText: String,
    val variant: GameVariant,
    val speed: Speed,
    /** Space-joined SAN move text, or null. */
    val sans: String?,
    val finished: Boolean,
    /** Staked, two-player game — the only games we let search engines index. */
    val rated: Boolean,
    /**
     * The table is still open — one seat empty, no moves yet. Shared links point
     * at open tables more often than at anything else, so the shell has to be
     * able to describe one rather than call it missing.
     */
    val waiting: Boolean,
    /** What each side is putting up, for the invite copy. */
    val stake: BigDecimal,
    val createdAt: Instant?,
)

/** Read-side of the `game` module needed by the SEO shell and sitemap. */
interface SeoGameProvider {
    /** The game summary for [id], or null when no such game exists. */
    fun summaryById(id: String): SeoGameSummary?

    /** Ids of finished, rated games, paginated — for the games sitemap. */
    fun finishedRatedIds(page: Int, size: Int): List<String>

    /** Count of finished, rated games, to size the games sitemap. */
    fun countFinishedRated(): Long
}
