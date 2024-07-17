package com.playchess2earn.chess.configuration

import com.playchess2earn.chess.exception.ApiException
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.context.annotation.Configuration
import org.springframework.http.HttpStatus

@Configuration
@ConfigurationProperties("jwt")
class JwtProps {
    lateinit var redirectUris: Map<String, RedirectUri>

    fun getRedirectUri(key: String): RedirectUri =
        redirectUris[key]
            ?: redirectUris.values.firstOrNull { uri -> uri.isDefault }
            ?: throw ApiException(
                HttpStatus.NOT_FOUND.value(),
                "No default redirect URI found",
            )

    data class RedirectUri(
        val endpoint: String? = null,
        val host: String? = null,
        val isDefault: Boolean = false,
    )
}