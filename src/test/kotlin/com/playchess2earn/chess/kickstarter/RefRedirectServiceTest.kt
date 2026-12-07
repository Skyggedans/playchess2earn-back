package com.playchess2earn.chess.kickstarter

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class RefRedirectServiceTest {
    private val tags = FakeRefTagRepository().apply { save(KickstarterFakes.tag("chessqueen-yt", influencerId = 7)) }
    private val clicks = FakeRefClickRepository()

    private fun service(campaign: FakeCampaignRepository) = RefRedirectService(tags, clicks, KickstarterCampaignService(campaign))

    private val iphone = "Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) AppleWebKit/605.1.15 Mobile/15E148"

    @Test
    fun `before launch a known tag goes to our landing with the tag`() {
        val target = service(KickstarterFakes.campaign()).redirect("chessqueen-yt", RefRequest(country = "DE", userAgent = iphone, referrer = null))

        assertThat(target).isEqualTo("/kickstarter?ref=chessqueen-yt")
    }

    @Test
    fun `after launch a known tag goes to the campaign with the tag`() {
        val campaign = KickstarterFakes.campaign(KickstarterCampaignStatus.LIVE, url = "https://www.kickstarter.com/projects/pic/board")

        val target = service(campaign).redirect("chessqueen-yt", RefRequest())

        assertThat(target).isEqualTo("https://www.kickstarter.com/projects/pic/board?ref=chessqueen-yt")
    }

    @Test
    fun `a campaign URL that already has a query keeps it`() {
        val campaign = KickstarterFakes.campaign(KickstarterCampaignStatus.LIVE, url = "https://www.kickstarter.com/projects/pic/board?lang=en")

        assertThat(service(campaign).redirect("chessqueen-yt", RefRequest()))
            .isEqualTo("https://www.kickstarter.com/projects/pic/board?lang=en&ref=chessqueen-yt")
    }

    @Test
    fun `a live campaign with no URL set yet still lands on our page`() {
        val target = service(KickstarterFakes.campaign(KickstarterCampaignStatus.LIVE, url = null)).redirect("chessqueen-yt", RefRequest())

        assertThat(target).isEqualTo("/kickstarter?ref=chessqueen-yt")
    }

    @Test
    fun `an unknown tag redirects without a ref and records no click`() {
        val before = service(KickstarterFakes.campaign()).redirect("nobody", RefRequest())
        val campaign = KickstarterFakes.campaign(KickstarterCampaignStatus.LIVE, url = "https://www.kickstarter.com/projects/pic/board")
        val after = service(campaign).redirect("Nobody", RefRequest())

        assertThat(before).isEqualTo("/kickstarter")
        assertThat(after).isEqualTo("https://www.kickstarter.com/projects/pic/board")
        assertThat(clicks.rows).isEmpty()
    }

    @Test
    fun `a click keeps the tag, the country, the device and the referrer and nothing that names the visitor`() {
        service(KickstarterFakes.campaign()).redirect(
            "ChessQueen-YT",
            RefRequest(country = "de", userAgent = iphone, referrer = "https://www.youtube.com/watch?v=abc"),
        )

        val click = clicks.rows.single()

        assertThat(click.tag).isEqualTo("chessqueen-yt")
        assertThat(click.country).isEqualTo("DE")
        assertThat(click.deviceType).isEqualTo(RefDeviceType.MOBILE)
        assertThat(click.referrer).isEqualTo("https://www.youtube.com/watch?v=abc")
        assertThat(RefClick::class.java.declaredFields.map { it.name }).doesNotContain("ip", "ipAddress", "visitorKey", "userAgent")
    }

    @Test
    fun `cloudflare's unknown and tor countries are stored as no country`() {
        val redirect = service(KickstarterFakes.campaign())

        redirect.redirect("chessqueen-yt", RefRequest(country = "XX"))
        redirect.redirect("chessqueen-yt", RefRequest(country = "T1"))

        assertThat(clicks.rows.map { it.country }).containsOnlyNulls()
    }

    @Test
    fun `the device type is read from the user agent`() {
        assertThat(RefDeviceType.of(iphone)).isEqualTo(RefDeviceType.MOBILE)
        assertThat(RefDeviceType.of("Mozilla/5.0 (iPad; CPU OS 17_0 like Mac OS X)")).isEqualTo(RefDeviceType.TABLET)
        assertThat(RefDeviceType.of("Mozilla/5.0 (Macintosh; Intel Mac OS X 14_0) Chrome/130")).isEqualTo(RefDeviceType.DESKTOP)
        assertThat(RefDeviceType.of("Googlebot/2.1 (+http://www.google.com/bot.html)")).isEqualTo(RefDeviceType.BOT)
        assertThat(RefDeviceType.of(null)).isEqualTo(RefDeviceType.UNKNOWN)
    }
}
