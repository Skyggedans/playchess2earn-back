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
    private val origin = "https://playchess2earn.com"
    private val userProvider = mock(SeoUserProvider::class.java)
    private val gameProvider = mock(SeoGameProvider::class.java)
    private val service = SeoSitemapService(userProvider, gameProvider, origin)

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
}
