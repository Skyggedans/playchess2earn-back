package com.playchess2earn.chess.service.impl

import com.playchess2earn.chess.dto.EmailDto
import com.playchess2earn.chess.exception.ApiException
import com.playchess2earn.chess.service.EmailService
import jakarta.mail.MessagingException
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.i18n.LocaleContextHolder
import org.springframework.http.HttpStatus
import org.springframework.mail.javamail.JavaMailSender
import org.springframework.mail.javamail.MimeMessageHelper
import org.springframework.scheduling.annotation.Async
import org.springframework.stereotype.Service
import org.thymeleaf.TemplateEngine
import org.thymeleaf.context.Context

@Service
class MailGunEmailServiceImpl(
    private val javaMailSender: JavaMailSender, private val htmlTemplateEngine: TemplateEngine,
    @Value("\${spring.mail.username}") private val sender: String,
    @Value("\${spring.mail.domain}") private val domain: String,
) : EmailService {
    @Async
    override fun sendHtml(email: EmailDto) {
        val mimeMessage = javaMailSender.createMimeMessage()
        val mimeMessageHelper: MimeMessageHelper

        try {
            val ctx = Context(LocaleContextHolder.getLocale()).apply {
                setVariable("email", email.recipient)
                setVariable("url", domain + email.url)
            }

            val htmlContent = htmlTemplateEngine.process(email.templateName, ctx)

            mimeMessageHelper = MimeMessageHelper(mimeMessage, true).apply {
                setFrom(sender)
                setTo(email.recipient)
                setText(htmlContent, true)
                setSubject(email.subject)
            }

            javaMailSender.send(mimeMessageHelper.mimeMessage)
        } catch (e: MessagingException) {
            throw ApiException(HttpStatus.BAD_REQUEST.value(), e.message ?: "Error sending email")
        }
    }
}