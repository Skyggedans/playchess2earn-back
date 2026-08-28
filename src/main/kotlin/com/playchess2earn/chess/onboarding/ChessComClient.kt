package com.playchess2earn.chess.onboarding

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.annotation.JsonProperty
import org.springframework.http.HttpHeaders
import org.springframework.http.client.SimpleClientHttpRequestFactory
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import java.time.Duration

@JsonIgnoreProperties(ignoreUnknown = true)
data class ChessComProfile(
    val username: String? = null,
    /** Same field, same meaning, as lichess's — chess.com publishes it too. */
    val title: String? = null,
    val name: String? = null,
    val location: String? = null,
    val url: String? = null,
)

@JsonIgnoreProperties(ignoreUnknown = true)
data class ChessComStatEntry(
    val rating: Int? = null,
    val rd: Int? = null,
    val date: Long? = null,
)

@JsonIgnoreProperties(ignoreUnknown = true)
data class ChessComRecord(
    val win: Int = 0,
    val loss: Int = 0,
    val draw: Int = 0,
)

@JsonIgnoreProperties(ignoreUnknown = true)
data class ChessComStatCategory(
    val last: ChessComStatEntry? = null,
    val best: ChessComStatEntry? = null,
    val record: ChessComRecord? = null,
) {
    /** Total rated games in this speed, used as the min-games trust floor. */
    val games: Int
        get() = record?.let { it.win + it.loss + it.draw } ?: 0
}

@JsonIgnoreProperties(ignoreUnknown = true)
data class ChessComStats(
    @param:JsonProperty("chess_bullet")
    val bullet: ChessComStatCategory? = null,
    @param:JsonProperty("chess_blitz")
    val blitz: ChessComStatCategory? = null,
    @param:JsonProperty("chess_rapid")
    val rapid: ChessComStatCategory? = null,
    @param:JsonProperty("chess_daily")
    val daily: ChessComStatCategory? = null,
)

/**
 * Thin wrapper over the two Chess.com Published-Data endpoints used for linking:
 * the public profile (whose Name/Location we read for the ownership-proof token)
 * and the per-speed rating stats. Read-only and unauthenticated, but a
 * descriptive `User-Agent` header is required by the API.
 */
@Component
class ChessComClient(
    private val properties: ChessComProperties,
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
            .baseUrl(properties.playerUrl)
            .defaultHeader(HttpHeaders.USER_AGENT, properties.userAgent)
            .requestFactory(requestFactory)
            .build()
    }

    /** Public profile for [username]; throws on 4xx (404 => unknown username). */
    fun profile(username: String): ChessComProfile =
        restClient
            .get()
            .uri("/{username}", username.lowercase())
            .retrieve()
            .body(ChessComProfile::class.java)
            ?: throw IllegalStateException("Chess.com returned no profile")

    /** Per-speed rating stats for [username]. */
    fun stats(username: String): ChessComStats =
        restClient
            .get()
            .uri("/{username}/stats", username.lowercase())
            .retrieve()
            .body(ChessComStats::class.java)
            ?: throw IllegalStateException("Chess.com returned no stats")
}
