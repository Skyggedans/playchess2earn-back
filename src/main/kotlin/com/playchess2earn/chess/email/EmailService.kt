package com.playchess2earn.chess.email

import com.playchess2earn.chess.shared.config.AsyncConfig
import com.playchess2earn.chess.shared.exception.ApiException
import jakarta.mail.MessagingException
import jakarta.mail.internet.InternetAddress
import org.springframework.context.i18n.LocaleContextHolder
import org.springframework.http.HttpStatus
import org.springframework.mail.javamail.JavaMailSender
import org.springframework.mail.javamail.MimeMessageHelper
import org.springframework.scheduling.annotation.Async
import org.springframework.stereotype.Service
import org.thymeleaf.TemplateEngine
import org.thymeleaf.context.Context


@Service
class EmailService(
    private val mailProps: MailProperties,
    private val javaMailSender: JavaMailSender,
    private val htmlTemplateEngine: TemplateEngine
)  {
    @Async(AsyncConfig.MAIL_EXECUTOR)
    fun sendHtml(email: EmailDto) {
        val mimeMessage = javaMailSender.createMimeMessage()
        val mimeMessageHelper: MimeMessageHelper

        try {
            val ctx = Context(LocaleContextHolder.getLocale()).apply {
                setVariable("email", email.recipient)

                if (email.url != null) {
                    setVariable("url", mailProps.domain + email.url)
                }

                email.variables.forEach { (key, value) -> setVariable(key, value) }
            }

            val htmlContent = htmlTemplateEngine.process(email.templateName, ctx)

            mimeMessageHelper = MimeMessageHelper(mimeMessage, true).apply {
                // Never the SMTP login: a relay refuses its own account as a sender (EG-863).
                setFrom(InternetAddress(mailProps.from ?: DEFAULT_FROM))
                mailProps.replyTo?.takeIf { it.isNotBlank() }?.let { setReplyTo(it) }
                setTo(email.recipient)
                // A plain-text part beside the HTML (EG-864).
                setText(MailText.from(htmlContent), htmlContent)
                setSubject(email.subject)
            }

            email.headers.forEach { (name, value) -> mimeMessage.setHeader(name, value) }

            javaMailSender.send(mimeMessageHelper.mimeMessage)
        } catch (e: MessagingException) {
            throw ApiException(HttpStatus.BAD_REQUEST, e.message ?: "Error sending email")
        }
    }

    private companion object {
        const val DEFAULT_FROM = "PlayInChess <noreply@playinchess.com>"
    }
}
