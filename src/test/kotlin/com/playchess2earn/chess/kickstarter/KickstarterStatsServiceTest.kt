package com.playchess2earn.chess.kickstarter

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.util.Date

class KickstarterStatsServiceTest {
    @Test
    fun `an influencer's tags add up to one row of clicks and confirmed subscriptions`() {
        val tags =
            FakeRefTagRepository().apply {
                save(KickstarterFakes.tag("chessqueen", influencerId = 7))
                save(KickstarterFakes.tag("chessqueen-yt", influencerId = 7, platform = RefTagPlatform.YOUTUBE))
                save(KickstarterFakes.tag("chessqueen-tt", influencerId = 7, platform = RefTagPlatform.TIKTOK))
                save(KickstarterFakes.tag("pawnstar", influencerId = 8))
                save(KickstarterFakes.tag("site"))
            }
        val clicks =
            FakeRefClickRepository().apply {
                listOf("chessqueen-yt", "chessqueen-yt", "chessqueen-tt", "pawnstar", "site").forEach {
                    save(RefClick(tag = it, deviceType = RefDeviceType.DESKTOP))
                }
            }
        val subscriptions =
            FakeLaunchSubscriptionRepository().apply {
                save(LaunchSubscription(email = "a@x.io", refTag = "chessqueen-yt", confirmTokenHash = "h1", confirmedAt = Date()))
                save(LaunchSubscription(email = "b@x.io", refTag = "chessqueen-tt", confirmTokenHash = "h2", confirmedAt = Date()))
                save(LaunchSubscription(email = "c@x.io", refTag = "chessqueen-tt", confirmTokenHash = "h3"))
            }

        val stats = KickstarterStatsService(tags, clicks, subscriptions).byInfluencer()

        val queen = stats.single { it.influencerId == 7L }

        assertThat(queen.clicks).isEqualTo(3)
        assertThat(queen.subscriptions).isEqualTo(2)
        assertThat(queen.tags.map { it.tag }).containsExactlyInAnyOrder("chessqueen", "chessqueen-yt", "chessqueen-tt")
        assertThat(queen.tags.single { it.tag == "chessqueen-yt" }.clicks).isEqualTo(2)
        assertThat(stats.single { it.influencerId == 8L }.clicks).isEqualTo(1)
        assertThat(stats.single { it.influencerId == null }.tags.single().tag).isEqualTo("site")
    }
}
