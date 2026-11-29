package com.playchess2earn.chess.email

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.context.annotation.Configuration
import org.springframework.mail.javamail.JavaMailSender
import org.springframework.mail.javamail.JavaMailSenderImpl

/**
 * Spring itself can build [EmailConfig] (EG-863).
 *
 * A Kotlin default on one of its constructor parameters gave it a second,
 * synthetic constructor; Spring could not choose between the two, looked for a
 * no-argument one and the application did not start, which the tests that
 * call the constructor by hand never saw.
 */
class EmailConfigWiringTest {
    @Configuration
    @EnableConfigurationProperties(MailProperties::class)
    class Properties

    @Test
    fun `the application context builds the mail sender with the configured timeout`() {
        ApplicationContextRunner()
            .withUserConfiguration(Properties::class.java, EmailConfig::class.java)
            .withPropertyValues(
                "spring.mail.host=smtp.example.com",
                "spring.mail.port=587",
                "spring.mail.properties.mail.smtp.timeout=7000",
            ).run { context ->
                assertThat(context).hasNotFailed()

                val sender = context.getBean(JavaMailSender::class.java) as JavaMailSenderImpl

                assertThat(sender.javaMailProperties).containsEntry("mail.smtp.timeout", "7000")
            }
    }
}
