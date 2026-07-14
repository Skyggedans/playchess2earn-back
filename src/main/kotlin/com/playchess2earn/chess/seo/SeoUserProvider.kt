package com.playchess2earn.chess.seo

import java.time.Instant


/**
 * A public player profile, reduced to the primitives an SEO page renders. Uses
 * no `user`-module types so the `seo` module never depends on `user` — the
 * implementing adapter lives in `user` (which may depend on `seo`), inverting
 * what would otherwise be a module cycle (same pattern as `UserGameStatsProvider`).
 */
data class SeoProfile(
    val nickname: String,
    val rating: Int,
    val bio: String?,
    val country: String?,
    val avatarUrl: String?,
    val gamesCompleted: Int,
    val joinedAt: Instant?,
)

/** Read-side of the `user` module needed by the SEO shell and sitemap. */
interface SeoUserProvider {
    /** The public profile for [nickname], or null when no such user exists. */
    fun profileByNickname(nickname: String): SeoProfile?

    /** Nicknames of enabled (active) users, paginated — for the profiles sitemap. */
    fun enabledNicknames(page: Int, size: Int): List<String>

    /** Count of enabled users, to size the profiles sitemap. */
    fun countEnabled(): Long
}
