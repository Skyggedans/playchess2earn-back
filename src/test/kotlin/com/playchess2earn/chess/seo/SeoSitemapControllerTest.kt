package com.playchess2earn.chess.seo

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock


class SeoSitemapControllerTest {
    private val sitemapService = mock(SeoSitemapService::class.java)
    private val controller = SeoSitemapController(sitemapService)

    @Test
    fun `index delegates to the service`() {
        given(sitemapService.index()).willReturn("<sitemapindex/>")

        assertThat(controller.index()).isEqualTo("<sitemapindex/>")
    }

    @Test
    fun `profiles passes the requested page through`() {
        given(sitemapService.profilesSitemap(2)).willReturn("PAGE2")

        assertThat(controller.profiles(2)).isEqualTo("PAGE2")
    }

    @Test
    fun `games passes the requested page through`() {
        given(sitemapService.gamesSitemap(5)).willReturn("GAMES5")

        assertThat(controller.games(5)).isEqualTo("GAMES5")
    }

    @Test
    fun `robots delegates to the service`() {
        given(sitemapService.robots()).willReturn("robots")

        assertThat(controller.robots()).isEqualTo("robots")
    }
}
