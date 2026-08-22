package com.playchess2earn.chess.seo

import java.time.Instant

/**
 * A public brand page, reduced to the primitives an SEO fragment renders.
 *
 * Uses no `sponsor`-module types, so `seo` never depends on `sponsor` — the
 * implementing adapter lives in `sponsor`, which may depend on `seo`. Same
 * inversion as [SeoUserProvider] and [SeoGameProvider].
 */
data class SeoSponsor(
    val slug: String,
    val name: String,
    val about: String?,
    val logoUrl: String?,
    val website: String?,
    val industry: String,
    val verified: Boolean,
    val tournamentsSponsored: Int,
    val playersReached: Long,
    val events: List<SeoSponsorEvent>,
)

/** One of the brand's events, for the crawlable list. */
data class SeoSponsorEvent(
    val name: String,
    val startsAt: Instant,
)

/** Read-side of the `sponsor` module needed by the SEO shell and sitemap. */
interface SeoSponsorProvider {
    /** The public brand at [slug], or null when there is none. */
    fun sponsorBySlug(slug: String): SeoSponsor?

    /** Slugs of publicly visible brands, paginated — for the sponsors sitemap. */
    fun publicSlugs(page: Int, size: Int): List<String>

    /** Count of publicly visible brands, to size that sitemap. */
    fun countPublic(): Long
}
