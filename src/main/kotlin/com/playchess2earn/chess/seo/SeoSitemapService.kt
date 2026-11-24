package com.playchess2earn.chess.seo

import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service
import org.springframework.web.util.UriUtils
import java.nio.charset.StandardCharsets


/**
 * Builds the SEO discovery documents served at the web origin (nginx proxies
 * `/sitemap*.xml` and `/robots.txt` to these): a sitemap index fanning out to
 * per-type sub-sitemaps, the sub-sitemaps themselves (paginated at
 * [PAGE_SIZE] URLs), and robots.txt.
 *
 * Indexation policy (mirrors [SeoService]): every enabled profile, only finished
 * rated games; private/auth routes are disallowed in robots and never listed.
 * Not cached — sitemaps are fetched rarely and each response is one count + one
 * id-projection page, so staleness is avoided (cf. the games_cache desync).
 */
@Service
class SeoSitemapService(
    private val userProvider: SeoUserProvider,
    private val gameProvider: SeoGameProvider,
    private val sponsorProvider: SeoSponsorProvider,
    @Value("\${seo.public-origin:https://playinchess.com}")
    private val origin: String,
) {
    fun index(): String {
        val profilePages = pageCount(userProvider.countEnabled())
        val gamePages = pageCount(gameProvider.countFinishedRated())
        val sponsorPages = pageCount(sponsorProvider.countPublic())

        return buildString {
            append(XML_DECL)
            append("<sitemapindex xmlns=\"$SITEMAP_NS\">")
            append(sitemapEntry("$origin/sitemap-static.xml"))

            for (page in 0 until profilePages) {
                append(sitemapEntry("$origin/sitemap-profiles.xml?page=$page"))
            }

            for (page in 0 until gamePages) {
                append(sitemapEntry("$origin/sitemap-games.xml?page=$page"))
            }

            for (page in 0 until sponsorPages) {
                append(sitemapEntry("$origin/sitemap-sponsors.xml?page=$page"))
            }

            append("</sitemapindex>")
        }
    }

    /**
     * The literal pages worth crawling. `/welcome` is the promo landing a
     * signed-out visitor is redirected to from `/`, so it is the entry point
     * search sees — listing it is the point of having a static sitemap at all.
     *
     * `/puzzles` is deliberately absent: it bounces a signed-out visitor to
     * /signin, so listing it would send a crawler to a redirect (EG-325).
     */
    fun staticSitemap(): String =
        urlset(
            listOf(
                "$origin/",
                "$origin/welcome",
                "$origin/players",
                "$origin/watch",
                "$origin/tournaments",
                "$origin/sponsors",
            ) + (SeoService.CONTENT_PAGE_PATHS + SeoService.BLOG_POST_PATHS).map { "$origin$it" },
        )

    fun sponsorsSitemap(page: Int): String =
        urlset(sponsorProvider.publicSlugs(page, PAGE_SIZE).map { "$origin/sponsor/${enc(it)}" })

    fun profilesSitemap(page: Int): String =
        urlset(userProvider.enabledNicknames(page, PAGE_SIZE).map { "$origin/@${enc(it)}" })

    fun gamesSitemap(page: Int): String =
        urlset(gameProvider.finishedRatedIds(page, PAGE_SIZE).map { "$origin/${enc(it)}" })

    fun robots(): String = buildString {
        appendLine("User-agent: *")
        appendLine("Allow: /")
        appendLine()

        for (path in DISALLOWED) appendLine("Disallow: $path")

        appendLine()
        appendLine("Sitemap: $origin/sitemap.xml")
    }

    private fun urlset(locs: List<String>): String = buildString {
        append(XML_DECL)
        append("<urlset xmlns=\"$SITEMAP_NS\">")

        for (loc in locs) append("<url><loc>${xml(loc)}</loc></url>")

        append("</urlset>")
    }

    private fun sitemapEntry(loc: String): String = "<sitemap><loc>${xml(loc)}</loc></sitemap>"

    private fun pageCount(total: Long): Int =
        if (total <= 0) 0 else ((total + PAGE_SIZE - 1) / PAGE_SIZE).toInt()

    /** URL-encode a path segment for a sitemap <loc> (e.g. a nickname with spaces). */
    private fun enc(value: String): String =
        UriUtils.encodePathSegment(value, StandardCharsets.UTF_8)

    /** XML-escape a <loc> value (path segments allow `&`/`'`, which are invalid raw in XML). */
    private fun xml(value: String): String = value
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")

    private companion object {
        const val PAGE_SIZE = 50_000
        const val XML_DECL = """<?xml version="1.0" encoding="UTF-8"?>"""
        const val SITEMAP_NS = "http://www.sitemaps.org/schemas/sitemap/0.9"

        val DISALLOWED = listOf(
            "/settings",
            "/@me",
            "/signin",
            "/signup",
            "/add-funds",
            "/forgot-password",
            "/reset-password",
            "/emailconfirm",
            // A brand's private area. /sponsor/{slug} is the public half and is
            // indexed; everything under /brand is the team's own workspace.
            "/brand",
        )
    }
}
