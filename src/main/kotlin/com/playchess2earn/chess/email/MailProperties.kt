package com.playchess2earn.chess.email

import org.springframework.boot.context.properties.ConfigurationProperties


@ConfigurationProperties(prefix = "spring.mail")
data class MailProperties(
    val domain: String?,
    val host: String?,
    val port: Int?,
    val username: String?,
    val password: String?,
)