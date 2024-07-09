package com.playchess2earn.chess.props

import org.springframework.boot.context.properties.ConfigurationProperties

//@PropertySource("classpath:application.yml")
@ConfigurationProperties(prefix = "jwt")
data class JwtProperties(
    val secretKey: String,
    val accessTokenExpireInHours: Long,
    val refreshTokenExpireInHours: Long,
)