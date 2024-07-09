package com.playchess2earn.chess.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty

@JsonInclude(JsonInclude.Include.NON_NULL)
data class TokenDto(
    @JsonProperty("accessToken")
    val accessToken: String,

    @JsonProperty("refreshToken")
    val refreshToken: String,
)