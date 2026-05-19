package com.playchess2earn.chess.shared.web

import org.springframework.boot.context.properties.ConfigurationProperties


@ConfigurationProperties(prefix = "cors")
data class CorsProperties(
    val subdomains: List<String>,
)