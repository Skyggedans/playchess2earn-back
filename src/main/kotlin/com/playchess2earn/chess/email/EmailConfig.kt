package com.playchess2earn.chess.email

import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Primary
import org.springframework.mail.javamail.JavaMailSender
import org.springframework.mail.javamail.JavaMailSenderImpl
import org.thymeleaf.TemplateEngine
import org.thymeleaf.spring6.SpringTemplateEngine
import org.thymeleaf.templatemode.TemplateMode
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver
import org.thymeleaf.templateresolver.ITemplateResolver


@Configuration
class EmailConfig(
    private val mailProps: MailProperties,
    @param:Value("\${spring.mail.properties.mail.smtp.timeout:10000}")
    private val smtpTimeoutMs: Long = 10_000,
) {
    @Bean
    @Primary
    fun emailTemplateEngine(): TemplateEngine = SpringTemplateEngine().apply {
        addTemplateResolver(emailTemplateResolver())
    }

    private fun emailTemplateResolver(): ITemplateResolver = ClassLoaderTemplateResolver().apply {
        resolvablePatterns = setOf("*")
        prefix = "/templates/"
        suffix = ".html"
        templateMode = TemplateMode.HTML
        characterEncoding = "UTF-8"
        isCacheable = false
    }

    @Bean
    fun javaMailSender(): JavaMailSender = JavaMailSenderImpl().apply {
        host = mailProps.host
        port = mailProps.port!!
        username = mailProps.username
        password = mailProps.password
        javaMailProperties = mapOf(
            "mail.transport.protocol" to "smtp",
            "mail.smtp.auth" to "true",
            "mail.smtp.starttls.enable" to "true",
            // This bean bypasses Boot's mail auto-configuration, so
            // spring.mail.properties never reach it (EG-863).
            "mail.smtp.connectiontimeout" to smtpTimeoutMs.toString(),
            "mail.smtp.timeout" to smtpTimeoutMs.toString(),
            "mail.smtp.writetimeout" to smtpTimeoutMs.toString(),
        ).toProperties()
    }
}