package com.playchess2earn.chess.analysis

import com.anthropic.client.AnthropicClient
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Lazy
import java.time.Duration

@Configuration
class AnthropicConfig {
    /**
     * The SDK client, built whether or not a key is configured: building it
     * calls nothing, and [ClaudeClient] never calls it without one. Spring
     * closes it on shutdown (`AutoCloseable`). Lazy, with [ClaudeClient]'s
     * lazy injection: nothing is built until the first call.
     */
    @Bean
    @Lazy
    fun anthropicClient(properties: AnthropicProperties): AnthropicClient =
        AnthropicOkHttpClient
            .builder()
            .apiKey(properties.apiKey.orEmpty())
            .timeout(Duration.ofMillis(properties.requestTimeoutMs))
            .maxRetries(MAX_RETRIES)
            .build()

    companion object {
        /** Retries after the first attempt; a recap's claim outlives all of them (EG-803). */
        const val MAX_RETRIES = 2
    }
}
