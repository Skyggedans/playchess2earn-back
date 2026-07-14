package com.playchess2earn.chess.seo

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock


class SeoControllerTest {
    private val seoService = mock(SeoService::class.java)
    private val controller = SeoController(seoService)

    @Test
    fun `head passes the original uri header to the service`() {
        given(seoService.renderHead("/@magnus")).willReturn("HEAD")

        assertThat(controller.head("/@magnus")).isEqualTo("HEAD")
    }

    @Test
    fun `head falls back to root when the header is absent`() {
        given(seoService.renderHead("/")).willReturn("ROOT")

        assertThat(controller.head(null)).isEqualTo("ROOT")
    }

    @Test
    fun `body passes the original uri header to the service`() {
        given(seoService.renderBody("/g1")).willReturn("BODY")

        assertThat(controller.body("/g1")).isEqualTo("BODY")
    }
}
