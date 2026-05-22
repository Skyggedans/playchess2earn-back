package com.playchess2earn.chess.shared.security

import org.springframework.boot.context.properties.ConfigurationProperties
import java.net.URI


@ConfigurationProperties("device-auth")
data class DeviceAuthProperties(
    val redirectUris: Map<String, RedirectUri> = emptyMap(),
    val allowedOrigins: List<String> = emptyList(),
) {
    fun getRedirectUri(key: String): RedirectUri? =
        redirectUris[key]
            ?: redirectUris.values.firstOrNull { it.isDefault }

    fun isAllowedRedirectUri(url: String): Boolean {
        val parsed = runCatching { URI(url) }.getOrNull() ?: return false

        return allowedOrigins.any { origin ->
            val allowed = runCatching { URI(origin) }.getOrNull() ?: return@any false
            parsed.scheme == allowed.scheme && parsed.host == allowed.host
        }
    }

    data class RedirectUri(
        val endpoint: String,
        val isDefault: Boolean = false,
    )
}