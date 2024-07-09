package com.playchess2earn.chess.configuration

import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.context.annotation.Configuration

@Configuration
@ConfigurationProperties("jwt")
class JwtProps {
    private lateinit var redirectsUri: Map<String, RedirectUri>

    fun getRedirectUri(key: String): RedirectUri? =
        redirectsUri[key] ?: redirectsUri.values.firstOrNull { url -> url.isDefault }

    data class RedirectUri(
        val endpoint: String? = null, val host: String? = null, val isDefault: Boolean = false,
    )
}