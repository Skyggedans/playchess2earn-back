package com.playchess2earn.chess.onboarding

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.annotation.JsonProperty
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.http.client.SimpleClientHttpRequestFactory
import org.springframework.stereotype.Component
import org.springframework.util.LinkedMultiValueMap
import org.springframework.web.client.RestClient
import java.time.Duration

@JsonIgnoreProperties(ignoreUnknown = true)
data class LichessToken(
    @param:JsonProperty("access_token")
    val accessToken: String,
    @param:JsonProperty("token_type")
    val tokenType: String? = null,
    @param:JsonProperty("expires_in")
    val expiresIn: Long? = null,
)

/** One lichess rating perf (per speed). `prov` marks a still-provisional rating. */
@JsonIgnoreProperties(ignoreUnknown = true)
data class LichessPerf(
    val games: Int = 0,
    val rating: Int? = null,
    val rd: Int? = null,
    val prov: Boolean = false,
)

@JsonIgnoreProperties(ignoreUnknown = true)
data class LichessPerfs(
    val bullet: LichessPerf? = null,
    val blitz: LichessPerf? = null,
    val rapid: LichessPerf? = null,
    val classical: LichessPerf? = null,
)

@JsonIgnoreProperties(ignoreUnknown = true)
data class LichessAccount(
    val id: String? = null,
    val username: String,
    /** GM / IM / FM / … — lichess publishes it beside the ratings we already take. */
    val title: String? = null,
    val perfs: LichessPerfs = LichessPerfs(),
)

/**
 * Thin wrapper over the two lichess OAuth endpoints used for account linking:
 * exchange the PKCE authorization code for a token, then read the authenticated
 * account (verified username + per-speed ratings). Mirrors the [RestClient] shape
 * used by the analysis module's clients.
 */
@Component
class LichessClient(
    private val properties: LichessProperties,
) {
    private val restClient: RestClient by lazy { buildClient() }

    private fun buildClient(): RestClient {
        val requestFactory =
            SimpleClientHttpRequestFactory().apply {
                setConnectTimeout(Duration.ofMillis(properties.requestTimeoutMs.toLong()))
                setReadTimeout(Duration.ofMillis(properties.requestTimeoutMs.toLong()))
            }

        return RestClient
            .builder()
            .requestFactory(requestFactory)
            .build()
    }

    /** Exchange a PKCE authorization [code] for an access token. */
    fun exchangeToken(
        code: String,
        codeVerifier: String,
        redirectUri: String,
    ): LichessToken {
        val form =
            LinkedMultiValueMap<String, String>().apply {
                add("grant_type", "authorization_code")
                add("code", code)
                add("code_verifier", codeVerifier)
                add("redirect_uri", redirectUri)
                add("client_id", properties.clientId)
            }

        return restClient
            .post()
            .uri(properties.tokenUrl)
            .contentType(MediaType.APPLICATION_FORM_URLENCODED)
            .body(form)
            .retrieve()
            .body(LichessToken::class.java)
            ?: throw IllegalStateException("Lichess returned no token")
    }

    /** Read the authenticated account — the verified username plus per-speed ratings. */
    fun account(accessToken: String): LichessAccount =
        restClient
            .get()
            .uri(properties.accountUrl)
            .header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
            .retrieve()
            .body(LichessAccount::class.java)
            ?: throw IllegalStateException("Lichess returned no account")
}
