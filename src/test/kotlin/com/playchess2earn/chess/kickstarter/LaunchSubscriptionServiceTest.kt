package com.playchess2earn.chess.kickstarter

import com.playchess2earn.chess.shared.event.SendEmailEvent
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.context.ApplicationEventPublisher

class LaunchSubscriptionServiceTest {
    private val tags =
        FakeRefTagRepository().apply {
            save(KickstarterFakes.tag("chessqueen-yt", influencerId = 7))
            save(KickstarterFakes.tag("pawnstar-tt", influencerId = 8))
        }
    private val subscriptions = FakeLaunchSubscriptionRepository()
    private val mails = mutableListOf<SendEmailEvent>()
    private val publisher = ApplicationEventPublisher { mails += it as SendEmailEvent }
    private val service =
        LaunchSubscriptionService(
            subscriptions = subscriptions,
            tags = tags,
            limiter = LaunchSubscriptionLimiter { _, _ -> },
            events = publisher,
            webClientBaseUrl = "https://playinchess.com",
        )

    private fun tokenFromMail(): String = (mails.last().email.variables["ctaUrl"] as String).substringAfter("confirm=")

    @Test
    fun `a subscription is saved under its normalized email with the tag it came with, and mails a confirmation`() {
        service.subscribe(SubscribeRequest(email = "  Fan@Example.COM ", refTag = "ChessQueen-YT"), ip = "1.2.3.4")

        val row = subscriptions.rows.single()

        assertThat(row.email).isEqualTo("fan@example.com")
        assertThat(row.refTag).isEqualTo("chessqueen-yt")
        assertThat(row.confirmedAt).isNull()
        assertThat(mails.single().email.recipient).isEqualTo("fan@example.com")
        assertThat(mails.single().email.variables["ctaUrl"] as String).startsWith("https://playinchess.com/kickstarter?confirm=")
    }

    @Test
    fun `the first tag a subscriber came with is kept when they come back through another`() {
        service.subscribe(SubscribeRequest(email = "fan@example.com", refTag = "chessqueen-yt"), ip = "1.2.3.4")
        service.subscribe(SubscribeRequest(email = "fan@example.com", refTag = "pawnstar-tt"), ip = "1.2.3.4")

        assertThat(subscriptions.rows.single().refTag).isEqualTo("chessqueen-yt")
    }

    @Test
    fun `a subscriber who came with no tag takes the first tag they come back with`() {
        service.subscribe(SubscribeRequest(email = "fan@example.com", refTag = null), ip = "1.2.3.4")
        service.subscribe(SubscribeRequest(email = "fan@example.com", refTag = "pawnstar-tt"), ip = "1.2.3.4")

        assertThat(subscriptions.rows.single().refTag).isEqualTo("pawnstar-tt")
    }

    @Test
    fun `an unknown tag is not stored`() {
        service.subscribe(SubscribeRequest(email = "fan@example.com", refTag = "made-up"), ip = "1.2.3.4")

        assertThat(subscriptions.rows.single().refTag).isNull()
    }

    @Test
    fun `the emailed link confirms the subscription, and only the hash of its token is stored`() {
        service.subscribe(SubscribeRequest(email = "fan@example.com", refTag = null), ip = "1.2.3.4")

        val token = tokenFromMail()

        assertThat(subscriptions.rows.single().confirmTokenHash).isNotEqualTo(token)
        assertThat(service.confirm(token)).isTrue()
        assertThat(subscriptions.rows.single().confirmedAt).isNotNull()
    }

    @Test
    fun `a wrong token confirms nothing`() {
        service.subscribe(SubscribeRequest(email = "fan@example.com", refTag = null), ip = "1.2.3.4")

        assertThat(service.confirm("not-the-token")).isFalse()
        assertThat(subscriptions.rows.single().confirmedAt).isNull()
    }

    @Test
    fun `a confirmed subscriber is not mailed again`() {
        service.subscribe(SubscribeRequest(email = "fan@example.com", refTag = null), ip = "1.2.3.4")
        assertThat(service.confirm(tokenFromMail())).isTrue()

        service.subscribe(SubscribeRequest(email = "fan@example.com", refTag = null), ip = "1.2.3.4")

        assertThat(mails).hasSize(1)
    }

    @Test
    fun `a filled honeypot is accepted silently and stores nothing`() {
        service.subscribe(SubscribeRequest(email = "bot@example.com", refTag = null, website = "http://spam"), ip = "1.2.3.4")

        assertThat(subscriptions.rows).isEmpty()
        assertThat(mails).isEmpty()
    }
}
