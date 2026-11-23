package com.playchess2earn.chess.analysis

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * Claude, which writes the post-game recap and answers the coach (EG-794).
 *
 * Off, or on with no key, the recap reads `FAILED` and the coach answers 503
 * `COACH_UNAVAILABLE`, as the Gemini recap did when it was switched off.
 */
@ConfigurationProperties(prefix = "anthropic")
data class AnthropicProperties(
    val enabled: Boolean = false,
    val apiKey: String? = null,
    val model: String = "claude-opus-5-5",
    /**
     * `low`, `medium`, `high`, `xhigh` or `max`. One value for the recap and the
     * coach: they share one cached prefix, and an effort change between two
     * calls is a cache miss.
     */
    val effort: String = "medium",
    /** The reply's ceiling, thinking included. */
    val maxTokens: Long = 8_000,
    val requestTimeoutMs: Long = 120_000,
) {
    /** Whether a call can be made at all. */
    val isAvailable: Boolean
        get() = enabled && !apiKey.isNullOrBlank()
}
