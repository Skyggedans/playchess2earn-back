package com.playchess2earn.chess.props

import org.springframework.boot.context.properties.ConfigurationProperties

@ConfigurationProperties(prefix = "jwt")
data class JwtProperties(
    val secretKey: String,
    val accessTokenExpireInHours: Long,
    val refreshTokenExpireInHours: Long,
    val redirectUris: RedirectUris,
) {
    data class RedirectUris(
        val desktop: RedirectUri,
        val web: RedirectUri,
    ) {
        data class RedirectUri(
            val endpoint: String,
            val isDefault: Boolean? = false,
        )
    }
}