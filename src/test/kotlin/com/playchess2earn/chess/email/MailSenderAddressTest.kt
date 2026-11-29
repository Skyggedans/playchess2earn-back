package com.playchess2earn.chess.email

import jakarta.mail.internet.InternetAddress
import jakarta.mail.internet.MimeMessage
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.mail.javamail.JavaMailSenderImpl
import org.thymeleaf.spring6.SpringTemplateEngine
import org.thymeleaf.templateresolver.StringTemplateResolver

/**
 * Mail goes out from the platform's own address, not from the SMTP login
 * (EG-863).
 *
 * On a relay such as Brevo the login is the relay account
 * (`xxx@smtp-brevo.com`), and a message whose From is that login is refused,
 * so no confirmation, password reset or withdrawal code ever reached a player.
 */
class MailSenderAddressTest {
    private class CapturingSender : JavaMailSenderImpl() {
        val sent = mutableListOf<MimeMessage>()

        override fun send(mimeMessage: MimeMessage) {
            sent += mimeMessage
        }
    }

    private val props =
        MailProperties(
            domain = "https://playinchess.com",
            host = "smtp-relay.brevo.com",
            port = 587,
            username = "c5a95f001@smtp-brevo.com",
            password = "secret",
            from = "PlayInChess <noreply@playinchess.com>",
            replyTo = "info@playinchess.com",
        )

    private fun send(): MimeMessage {
        val sender = CapturingSender()
        val engine = SpringTemplateEngine().apply { setTemplateResolver(StringTemplateResolver()) }

        EmailService(props, sender, engine).sendHtml(
            EmailDto(recipient = "player@example.com", subject = "Hi", templateName = "<p>hi</p>"),
        )

        return sender.sent.single()
    }

    @Test
    fun `the From is the platform address, never the SMTP login`() {
        val from = send().from.single() as InternetAddress

        assertThat(from.address).isEqualTo("noreply@playinchess.com")
        assertThat(from.personal).isEqualTo("PlayInChess")
    }

    @Test
    fun `a reply goes to the support inbox`() {
        val replyTo = send().replyTo.single() as InternetAddress

        assertThat(replyTo.address).isEqualTo("info@playinchess.com")
    }
}
