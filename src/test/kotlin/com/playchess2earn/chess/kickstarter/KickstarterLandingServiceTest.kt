package com.playchess2earn.chess.kickstarter

import com.playchess2earn.chess.shared.exception.ApiException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.util.Date

class KickstarterLandingServiceTest {
    private val campaignRows = KickstarterFakes.campaign()
    private val campaign: KickstarterCampaignService = KickstarterCampaignService(campaignRows)
    private val subscriptions = FakeLaunchSubscriptionRepository()
    private val content = FakeKickstarterContentRepository()
    private val votes = FakeKickstarterVoteRepository()
    private val tags = FakeRefTagRepository()
    private val landing: KickstarterLandingService =
        KickstarterLandingService(campaign, subscriptions, content, votes, RefTagService(tags), tags)

    private fun confirmed(
        count: Int,
        from: Int = 0,
    ) = (from until from + count).forEach {
        subscriptions.save(LaunchSubscription(email = "s$it@x.io", confirmTokenHash = "h$it", confirmedAt = Date()))
    }

    private fun withPoll() =
        content.save(
            KickstarterContent(
                pollQuestion = "Which colour should the board come in first?",
                pollOptionsText = "Walnut\nMaple\nEbony",
                isPollOpen = true,
            ),
        )

    @Test
    fun `the subscriber count stays hidden until it is switched on and above the threshold`() {
        confirmed(40)

        assertThat(landing.page(viewerUserId = null).subscriberCount).isNull()

        campaignRows.save(campaignRows.row!!.withCounter(isShown = true, threshold = 50))
        assertThat(landing.page(viewerUserId = null).subscriberCount).isNull()

        confirmed(60, from = 40)
        assertThat(landing.page(viewerUserId = null).subscriberCount).isEqualTo(100)
    }

    @Test
    fun `a signed-in account votes once, and a second vote changes nothing`() {
        withPoll()

        landing.vote(optionIndex = 0, userId = 7, email = null)
        landing.vote(optionIndex = 2, userId = 7, email = null)

        val poll = landing.page(viewerUserId = 7).poll!!

        assertThat(poll.counts).containsExactly(1, 0, 0)
        assertThat(poll.myChoice).isEqualTo(0)
    }

    @Test
    fun `a guest votes once per email, however the email is written`() {
        withPoll()

        landing.vote(optionIndex = 1, userId = null, email = "Fan@Example.com")
        landing.vote(optionIndex = 1, userId = null, email = " fan@example.COM ")
        landing.vote(optionIndex = 2, userId = null, email = "other@example.com")

        assertThat(landing.page(viewerUserId = null).poll!!.counts).containsExactly(0, 1, 1)
    }

    @Test
    fun `a vote needs an account or an email, an open poll and a real option`() {
        withPoll()

        assertThatThrownBy { landing.vote(optionIndex = 0, userId = null, email = null) }.isInstanceOf(ApiException::class.java)
        assertThatThrownBy { landing.vote(optionIndex = 9, userId = 7, email = null) }.isInstanceOf(ApiException::class.java)

        content.save(content.current()!!.copy(isPollOpen = false))

        assertThatThrownBy { landing.vote(optionIndex = 0, userId = 7, email = null) }.isInstanceOf(ApiException::class.java)
    }

    @Test
    fun `a signed-in account gets one personal share tag and keeps it`() {
        val first = landing.shareTag(userId = 7, nickname = "Magnus Fan")
        val second = landing.shareTag(userId = 7, nickname = "Magnus Fan")

        assertThat(first).isEqualTo("magnus-fan")
        assertThat(second).isEqualTo(first)
        assertThat(tags.rows.single { it.tag == first }.userId).isEqualTo(7)
    }

    @Test
    fun `faq and reward tiers come back in the order the admin wrote them`() {
        content.save(
            KickstarterContent(
                faqText = "When does it ship?\n[TBD]\n\nDoes it need Wi-Fi?\n[TBD]",
                tiersText = "Early bird | The board at the launch price | [TBD] | [TBD]\nClub pack | Four boards | [TBD] | [TBD]",
            ),
        )

        val page = landing.page(viewerUserId = null)

        assertThat(page.faq.map { it.question }).containsExactly("When does it ship?", "Does it need Wi-Fi?")
        assertThat(page.tiers.map { it.name }).containsExactly("Early bird", "Club pack")
        assertThat(page.tiers.first().price).isEqualTo("[TBD]")
    }
}
