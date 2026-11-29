package com.playchess2earn.chess.email

import jakarta.mail.Multipart
import jakarta.mail.internet.MimeMessage
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.mail.javamail.JavaMailSenderImpl
import org.thymeleaf.spring6.SpringTemplateEngine
import org.thymeleaf.templateresolver.StringTemplateResolver

/**
 * Every mail carries a plain-text part next to the HTML, and the headers its
 * sender asks for (EG-864): a mail with HTML alone scores as spam, and a
 * digest without List-Unsubscribe is filed there by Gmail.
 */
class MailPartsTest {
    private class CapturingSender : JavaMailSenderImpl() {
        val sent = mutableListOf<MimeMessage>()

        override fun send(mimeMessage: MimeMessage) {
            sent += mimeMessage
        }
    }

    private fun send(email: EmailDto): MimeMessage {
        val sender = CapturingSender()
        val engine = SpringTemplateEngine().apply { setTemplateResolver(StringTemplateResolver()) }
        val props = MailProperties("https://playinchess.com", "smtp.example.com", 587, "login", "secret")

        EmailService(props, sender, engine).sendHtml(email)

        return sender.sent.single().also { it.saveChanges() }
    }

    @Test
    fun `a mail has a plain-text part with its links beside the HTML`() {
        val message =
            send(
                EmailDto(
                    recipient = "zoe@example.com",
                    subject = "Hi",
                    templateName = "<p>Hello &amp; welcome</p><a href=\"https://playinchess.com/x?a=1&amp;b=2\">Open</a>",
                ),
            )

        val text = bodies(message).single { it.first.startsWith("text/plain") }.second
        val html = bodies(message).single { it.first.startsWith("text/html") }.second

        assertThat(text).contains("Hello & welcome").contains("Open: https://playinchess.com/x?a=1&b=2")
        assertThat(html).contains("<a href=")
    }

    @Test
    fun `the headers the sender asks for are on the message`() {
        val message =
            send(
                EmailDto(
                    recipient = "zoe@example.com",
                    subject = "Digest",
                    templateName = "<p>week</p>",
                    headers = mapOf("List-Unsubscribe" to "<https://playinchess.com/settings>"),
                ),
            )

        assertThat(message.getHeader("List-Unsubscribe")).containsExactly("<https://playinchess.com/settings>")
    }

    private fun bodies(message: MimeMessage): List<Pair<String, String>> {
        val out = mutableListOf<Pair<String, String>>()

        fun walk(part: Any, type: String) {
            if (part is Multipart) {
                (0 until part.count).forEach { i -> part.getBodyPart(i).let { walk(it.content, it.contentType) } }
            } else {
                out += type to part.toString()
            }
        }

        walk(message.content, message.contentType)

        return out
    }
}
