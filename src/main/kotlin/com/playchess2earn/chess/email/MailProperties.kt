package com.playchess2earn.chess.email

import org.springframework.boot.context.properties.ConfigurationProperties


@ConfigurationProperties(prefix = "spring.mail")
data class MailProperties(
    val domain: String?,
    val host: String?,
    val port: Int?,
    val username: String?,
    val password: String?,
    /** The From of every mail; a relay refuses its own login there (EG-863). */
    val from: String? = null,
    val replyTo: String? = null,
)
