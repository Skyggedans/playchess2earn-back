package com.playchess2earn.chess.service.impl;

import com.playchess2earn.chess.dto.Email;
import com.playchess2earn.chess.exception.ApiException;
import com.playchess2earn.chess.service.EmailService;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;

@Service
public class MailGunEmailServiceImpl implements EmailService {

    @Autowired
    private JavaMailSender javaMailSender;

    @Autowired
    private TemplateEngine htmlTemplateEngine;

    @Value("${spring.mail.username}")
    private String sender;

    @Value("${spring.mail.domain}")
    private String domain;

    @Override
    @Async
    public void sendHtml(Email email) {
        MimeMessage mimeMessage = javaMailSender.createMimeMessage();
        MimeMessageHelper mimeMessageHelper;
        try {
            final Context ctx = new Context(LocaleContextHolder.getLocale());
            ctx.setVariable("email", email.getRecipient());
            ctx.setVariable("url", domain + email.getUrl());

            final String htmlContent = this.htmlTemplateEngine.process(email.getTemplateName(), ctx);

            mimeMessageHelper = new MimeMessageHelper(mimeMessage, true);
            mimeMessageHelper.setFrom(sender);
            mimeMessageHelper.setTo(email.getRecipient());
            mimeMessageHelper.setText(htmlContent, true);
            mimeMessageHelper.setSubject(email.getSubject());

            javaMailSender.send(mimeMessage);
        } catch (MessagingException e) {
            throw new ApiException(400, e.getMessage());
        }
    }
}
