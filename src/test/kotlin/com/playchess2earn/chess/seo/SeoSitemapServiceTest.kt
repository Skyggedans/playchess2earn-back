package com.playchess2earn.chess.seo

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.w3c.dom.Document
import org.xml.sax.InputSource
import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory


class SeoSitemapServiceTest {
    private val origin = "https://playinchess.com"
    private val userProvider = mock(SeoUserProvider::class.java)
    private val gameProvider = mock(SeoGameProvider::class.java)
    private val sponsorProvider = mock(SeoSponsorProvider::class.java)
    private val service = SeoSitemapService(userProvider, gameProvider, sponsorProvider, origin)

    private fun parse(xml: String): Document =
        DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(InputSource(StringReader(xml)))

    @Test
    fun `index fans out to static plus one sub-sitemap per page and is well-formed`() {
        given(userProvider.countEnabled()).willReturn(3L)
        given(gameProvider.countFinishedRated()).willReturn(1L)

        val xml = service.index()

        assertThat(parse(xml).getElementsByTagName("sitemap").length).isEqualTo(3)
        assertThat(xml).contains("$origin/sitemap-static.xml")
        assertThat(xml).contains("$origin/sitemap-profiles.xml?page=0")
        assertThat(xml).contains("$origin/sitemap-games.xml?page=0")
    }

    @Test
    fun `index with no content still exposes the static sub-sitemap`() {
        given(userProvider.countEnabled()).willReturn(0L)
        given(gameProvider.countFinishedRated()).willReturn(0L)

        assertThat(parse(service.index()).getElementsByTagName("sitemap").length).isEqualTo(1)
    }

    @Test
    fun `profiles sitemap lists one escaped url per nickname and stays well-formed`() {
        given(userProvider.enabledNicknames(0, 50_000)).willReturn(listOf("magnus", "a&b"))

        val xml = service.profilesSitemap(0)

        // parse() throwing on an unescaped `&` is itself the escaping assertion.
        assertThat(parse(xml).getElementsByTagName("url").length).isEqualTo(2)
        assertThat(xml).contains("$origin/@magnus")
        assertThat(xml).contains("$origin/@a&amp;b")
    }

    @Test
    fun `games sitemap lists one url per id`() {
        given(gameProvider.finishedRatedIds(0, 50_000)).willReturn(listOf("g1", "g2"))

        val xml = service.gamesSitemap(0)

        assertThat(parse(xml).getElementsByTagName("url").length).isEqualTo(2)
        assertThat(xml).contains("$origin/g1")
        assertThat(xml).contains("$origin/g2")
    }

    @Test
    fun `profiles sitemap url-encodes a nickname with a space`() {
        given(userProvider.enabledNicknames(0, 50_000)).willReturn(listOf("Garry Kasparov"))

        val xml = service.profilesSitemap(0)

        assertThat(parse(xml).getElementsByTagName("url").length).isEqualTo(1)
        assertThat(xml).contains("$origin/@Garry%20Kasparov")
        assertThat(xml).doesNotContain("@Garry Kasparov")
    }

    @Test
    fun `robots allows crawling, disallows private routes and points to the sitemap`() {
        val robots = service.robots()

        assertThat(robots).contains("User-agent: *")
        assertThat(robots).contains("Allow: /")
        assertThat(robots).contains("Disallow: /settings")
        assertThat(robots).contains("Disallow: /@me")
        assertThat(robots).contains("Sitemap: $origin/sitemap.xml")
    }

    @Test
    fun `the sponsors sitemap lists every public brand`() {
        given(sponsorProvider.publicSlugs(0, 50_000)).willReturn(listOf("nordwing", "southwing"))

        val xml = service.sponsorsSitemap(0)

        assertThat(xml).contains("$origin/sponsor/nordwing")
        assertThat(xml).contains("$origin/sponsor/southwing")
    }

    @Test
    fun `the index fans out to the sponsors sitemap once there are brands`() {
        given(sponsorProvider.countPublic()).willReturn(3L)

        assertThat(service.index()).contains("sitemap-sponsors.xml?page=0")
    }

    @Test
    fun `the sponsors landing page is in the static sitemap`() {
        assertThat(service.staticSitemap()).contains("$origin/sponsors")
    }

    @Test
    fun `the promo landing is in the static sitemap`() {
        assertThat(service.staticSitemap()).contains("$origin/welcome")
    }

    @Test
    fun `the watch and tournament lists are in the static sitemap`() {
        // Both are public and now indexable, so a crawler is told they exist
        // rather than left to find them from a link (EG-325).
        assertThat(service.staticSitemap()).contains("$origin/watch")
        assertThat(service.staticSitemap()).contains("$origin/tournaments")
    }

    @Test
    fun `the public content pages are in the static sitemap`() {
        // Indexable since EG-831, so a crawler is told they exist.
        listOf(
            "promotions",
            "variants",
            "careers",
            "contact",
            "blog",
            "terms",
            "privacy",
            "fair-play",
            "eligible-jurisdictions",
        ).forEach { page ->
            assertThat(service.staticSitemap()).describedAs(page).contains("<loc>$origin/$page</loc>")
        }
    }

    @Test
    fun `every blog post is in the static sitemap`() {
        assertThat(service.staticSitemap()).contains("<loc>$origin/blog/how-playinchess-was-built</loc>")
    }

    @Test
    fun `the puzzles showcase is in the static sitemap`() {
        // EG-881: a signed-out visitor reads a showcase there now rather than
        // a redirect to /signin, so it is a page worth listing.
        assertThat(service.staticSitemap()).contains("<loc>$origin/puzzles</loc>")
    }

    @Test
    fun `a brand's private area is disallowed to crawlers`() {
        assertThat(service.robots()).contains("Disallow: /brand")
    }
}
