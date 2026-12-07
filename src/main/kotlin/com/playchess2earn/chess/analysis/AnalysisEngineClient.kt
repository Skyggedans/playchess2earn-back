package com.playchess2earn.chess.analysis

import com.fasterxml.jackson.databind.ObjectMapper
import org.springframework.http.MediaType
import org.springframework.http.client.SimpleClientHttpRequestFactory
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import java.time.Duration


data class AnalyzePositionRequest(
    val fen: String,
    val variant: String,
    val moveTimeMs: Int,
    /**
     * The engine's Skill Level, 0-20, for this one search — a bot playing
     * weaker than the engine can (EG-882). Null: full strength, as an analysis
     * always asks.
     */
    val skillLevel: Int? = null,
    /** A depth cap for this one search, still bounded by [moveTimeMs]. */
    val depth: Int? = null,
)

data class AnalyzePositionResponse(
    val cp: Int? = null,
    val mate: Int? = null,
    val depth: Int? = null,
    val bestMove: String? = null,
    val engine: String? = null,
    val engineVersion: String? = null,
)

data class AnalyzeGameRequest(
    val variant: String,
    val moveTimeMs: Int? = null,
    /** Position FEN *after* each ply, in order (excludes the start position). */
    val fens: List<String>,
    val sans: List<String> = emptyList(),
    val ucis: List<String> = emptyList(),
)

data class GameMoveAnalysis(
    val ply: Int,
    val side: String,
    val san: String? = null,
    val uci: String? = null,
    val cp: Int? = null,
    val mate: Int? = null,
    val bestMove: String? = null,
    /** The engine's line in the position before this ply — UCI, starting with
     * [bestMove], at most six plies — or null from an engine or a stored round
     * that has none. */
    val pv: List<String>? = null,
    val cpLoss: Int = 0,
    val judgment: String? = null,
    /** Position FEN after this ply — zipped in server-side (the engine doesn't
     * echo it) so the client can render the board for any round. */
    val fen: String? = null,
)

data class PlayerAccuracy(
    val accuracy: Double = 100.0,
    val acpl: Int = 0,
    val inaccuracies: Int = 0,
    val mistakes: Int = 0,
    val blunders: Int = 0,
)

data class AnalyzeGameResponse(
    val engine: String? = null,
    val engineVersion: String? = null,
    val depth: Int? = null,
    val moveTimeMs: Int = 0,
    val moves: List<GameMoveAnalysis> = emptyList(),
    val white: PlayerAccuracy = PlayerAccuracy(),
    val black: PlayerAccuracy = PlayerAccuracy(),
)

@Component
class AnalysisEngineClient(
    private val objectMapper: ObjectMapper,
    private val properties: AnalysisProperties,
) {
    private val restClient: RestClient by lazy { buildClient(properties.requestTimeoutMs) }

    /** Whole-game analysis can re-evaluate dozens of positions, so it gets a
     * dedicated client with a far longer read timeout. */
    private val gameRestClient: RestClient by lazy { buildClient(properties.gameRequestTimeoutMs) }

    private fun buildClient(timeoutMs: Int): RestClient {
        val requestFactory = SimpleClientHttpRequestFactory().apply {
            setConnectTimeout(Duration.ofMillis(properties.requestTimeoutMs.toLong()))
            setReadTimeout(Duration.ofMillis(timeoutMs.toLong()))
        }

        return RestClient.builder()
            .baseUrl(properties.engineUrl ?: "")
            .requestFactory(requestFactory)
            .build()
    }

    fun analyze(request: AnalyzePositionRequest): AnalyzePositionResponse {
        if (properties.engineUrl.isNullOrBlank()) {
            throw IllegalStateException("Analysis engine URL is not configured")
        }

        return restClient
            .post()
            .uri("/v1/evaluate")
            .contentType(MediaType.APPLICATION_JSON)
            .body(objectMapper.writeValueAsString(request))
            .retrieve()
            .body(AnalyzePositionResponse::class.java)
            ?: throw IllegalStateException("Analysis engine returned empty response")
    }

    fun analyzeGame(request: AnalyzeGameRequest): AnalyzeGameResponse {
        if (properties.engineUrl.isNullOrBlank()) {
            throw IllegalStateException("Analysis engine URL is not configured")
        }

        return gameRestClient
            .post()
            .uri("/v1/analyze-game")
            .contentType(MediaType.APPLICATION_JSON)
            .body(objectMapper.writeValueAsString(request))
            .retrieve()
            .body(AnalyzeGameResponse::class.java)
            ?: throw IllegalStateException("Analysis engine returned empty response")
    }
}
