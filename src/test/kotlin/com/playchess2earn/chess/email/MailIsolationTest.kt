package com.playchess2earn.chess.email

import com.playchess2earn.chess.shared.config.AsyncConfig
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.mail.javamail.JavaMailSenderImpl
import org.springframework.scheduling.annotation.Async
import java.io.File

/**
 * A mail server that hangs can only delay mail (EG-716).
 *
 * Sending ran on the shared async pool every module listener runs on, with no
 * SMTP timeouts -- JavaMail waits forever by default -- so ten mails to a
 * server that accepted and stalled stopped every listener on the replica.
 */
class MailIsolationTest {
    @Test
    fun `mail is sent on a pool of its own`() {
        val async = EmailService::class.java.getMethod("sendHtml", EmailDto::class.java).getAnnotation(Async::class.java)

        assertThat(async.value).isEqualTo(AsyncConfig.MAIL_EXECUTOR)
    }

    @Test
    fun `the SMTP client gives up on a connection, a read and a write`() {
        val smtp =
            File("src/main/resources/application.yml")
                .readLines()
                .dropWhile { it.trim() != "smtp:" }
                .take(12)
                .joinToString("\n")

        assertThat(smtp).contains("connectiontimeout: \${SPRING_MAIL_TIMEOUT_MS:10000}")
        assertThat(smtp).contains("timeout: \${SPRING_MAIL_TIMEOUT_MS:10000}")
        assertThat(smtp).contains("writetimeout: \${SPRING_MAIL_TIMEOUT_MS:10000}")
    }

    @Test
    fun `the timeouts reach the sender that actually talks to the SMTP server`() {
        val props = MailProperties("https://playinchess.com", "smtp.example.com", 587, "login", "secret")
        val sender = EmailConfig(props, smtpTimeoutMs = 7000).javaMailSender() as JavaMailSenderImpl

        assertThat(sender.javaMailProperties)
            .containsEntry("mail.smtp.connectiontimeout", "7000")
            .containsEntry("mail.smtp.timeout", "7000")
            .containsEntry("mail.smtp.writetimeout", "7000")
    }
}
