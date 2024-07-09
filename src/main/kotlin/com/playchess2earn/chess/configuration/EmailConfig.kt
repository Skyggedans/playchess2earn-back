package com.playchess2earn.chess.configuration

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
    @Value("\${spring.mail.host}") private val mailHost: String,
    @Value("\${spring.mail.port}") private val mailPort: Int,
    @Value("\${spring.mail.username}") private val mailUsername: String,
    @Value("\${spring.mail.password}") private val mailPassword: String,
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
        host = mailHost
        port = mailPort
        username = mailUsername
        password = mailPassword
        javaMailProperties = mapOf(
            "mail.transport.protocol" to "smtp",
            "mail.smtp.auth" to "true",
            "mail.smtp.starttls.enable" to "true"
        ).toProperties()
    }
}