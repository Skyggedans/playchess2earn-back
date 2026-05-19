package com.playchess2earn.chess.shared.security

import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.context.annotation.Configuration


@Configuration
@ConfigurationProperties("device-auth")
class DeviceAuthProperties {
    lateinit var redirectUris: Map<String, RedirectUri>

    fun getRedirectUri(key: String): RedirectUri? =
        redirectUris[key]
            ?: redirectUris.values.firstOrNull { uri -> uri.isDefault }

    data class RedirectUri(
        val endpoint: String,
        val isDefault: Boolean = false,
    )
}