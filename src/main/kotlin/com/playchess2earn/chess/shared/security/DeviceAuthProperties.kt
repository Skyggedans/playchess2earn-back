package com.playchess2earn.chess.shared.security

import org.springframework.boot.context.properties.ConfigurationProperties


@ConfigurationProperties("device-auth")
data class DeviceAuthProperties(
    val redirectUris: Map<String, RedirectUri> = emptyMap(),
    val allowedOrigins: List<String> = emptyList(),
) {
    fun getRedirectUri(key: String): RedirectUri? =
        redirectUris[key]
            ?: redirectUris.values.firstOrNull { it.isDefault }

    /** Port included; see [isAllowedRedirectOrigin] (EG-697). */
    fun isAllowedRedirectUri(url: String): Boolean = isAllowedRedirectOrigin(url, allowedOrigins)

    data class RedirectUri(
        val endpoint: String,
        val isDefault: Boolean = false,
        /**
         * Hand the tokens over in the query rather than the fragment (EG-694):
         * only for an endpoint whose listener never sees a fragment, as the
         * desktop app's loopback server does not.
         */
        val tokensInQuery: Boolean = false,
    )
}