package com.playchess2earn.chess.analysis

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.databind.ObjectMapper
import org.springframework.http.MediaType
import org.springframework.http.client.SimpleClientHttpRequestFactory
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import java.time.Duration


data class GeminiContent(val parts: List<GeminiPart>, val role: String? = null)

data class GeminiPart(val text: String)

data class GeminiGenerationConfig(val temperature: Double = 0.7)

data class GeminiGenerateRequest(
    val contents: List<GeminiContent>,
    val generationConfig: GeminiGenerationConfig = GeminiGenerationConfig(),
)

@JsonIgnoreProperties(ignoreUnknown = true)
data class GeminiCandidate(val content: GeminiContent? = null)

@JsonIgnoreProperties(ignoreUnknown = true)
data class GeminiGenerateResponse(val candidates: List<GeminiCandidate> = emptyList())

/**
 * Thin wrapper over Google's Generative Language REST API. One call —
 * `generateContent` — turns a prompt into a single text completion. The API key
 * is passed as the `x-goog-api-key` header.
 */
@Component
class GeminiClient(
    private val objectMapper: ObjectMapper,
    private val properties: GeminiProperties,
) {
    private val restClient: RestClient by lazy { buildClient() }

    private fun buildClient(): RestClient {
        val requestFactory = SimpleClientHttpRequestFactory().apply {
            setConnectTimeout(Duration.ofMillis(properties.requestTimeoutMs.toLong()))
            setReadTimeout(Duration.ofMillis(properties.requestTimeoutMs.toLong()))
        }

        return RestClient.builder()
            .baseUrl(properties.baseUrl)
            .requestFactory(requestFactory)
            .build()
    }

    /** Generate a single text completion for [prompt], or throw if unconfigured. */
    fun generate(prompt: String): String {
        val apiKey = properties.apiKey

        if (apiKey.isNullOrBlank()) {
            throw IllegalStateException("Gemini API key is not configured")
        }

        val request = GeminiGenerateRequest(
            contents = listOf(GeminiContent(parts = listOf(GeminiPart(prompt)))),
        )

        val response = restClient
            .post()
            .uri("/v1beta/models/{model}:generateContent", properties.model)
            .header("x-goog-api-key", apiKey)
            .contentType(MediaType.APPLICATION_JSON)
            .body(objectMapper.writeValueAsString(request))
            .retrieve()
            .body(GeminiGenerateResponse::class.java)
            ?: throw IllegalStateException("Gemini returned empty response")

        return response.candidates
            .firstOrNull()
            ?.content
            ?.parts
            ?.joinToString("") { it.text }
            ?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("Gemini returned no text")
    }
}
