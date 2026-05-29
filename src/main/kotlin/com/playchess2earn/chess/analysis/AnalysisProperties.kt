package com.playchess2earn.chess.analysis

import org.springframework.boot.context.properties.ConfigurationProperties


@ConfigurationProperties(prefix = "analysis")
data class AnalysisProperties(
    val enabled: Boolean = true,
    val engineUrl: String? = null,
    val moveTimeMs: Int = 150,
    val requestTimeoutMs: Int = 1500,
)
