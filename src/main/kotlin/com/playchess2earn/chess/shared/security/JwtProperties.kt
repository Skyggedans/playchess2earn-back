package com.playchess2earn.chess.shared.security

import org.springframework.boot.context.properties.ConfigurationProperties


@ConfigurationProperties(prefix = "jwt")
data class JwtProperties(
    val secretKey: String?,
    val accessTokenExpireInHours: Long?,
    val refreshTokenExpireInHours: Long?,
)
