package com.playchess2earn.chess.analysis

import org.springframework.boot.context.properties.ConfigurationProperties


@ConfigurationProperties(prefix = "gemini")
data class GeminiProperties(
    val enabled: Boolean = false,
    val apiKey: String? = null,
    val model: String = "gemini-2.5-flash",
    val baseUrl: String = "https://generativelanguage.googleapis.com",
    val requestTimeoutMs: Int = 30_000,
)
