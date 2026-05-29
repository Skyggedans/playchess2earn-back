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
)

data class AnalyzePositionResponse(
    val cp: Int? = null,
    val mate: Int? = null,
    val depth: Int? = null,
    val bestMove: String? = null,
    val engine: String? = null,
    val engineVersion: String? = null,
)

@Component
class AnalysisEngineClient(
    private val objectMapper: ObjectMapper,
    private val properties: AnalysisProperties,
) {
    private val restClient: RestClient by lazy {
        val requestFactory = SimpleClientHttpRequestFactory().apply {
            setConnectTimeout(Duration.ofMillis(properties.requestTimeoutMs.toLong()))
            setReadTimeout(Duration.ofMillis(properties.requestTimeoutMs.toLong()))
        }

        RestClient.builder()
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
}
