package com.playchess2earn.chess.user.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty


@JsonInclude(JsonInclude.Include.NON_NULL)
data class TokenDto(
    @param:JsonProperty("accessToken")
    val accessToken: String,

    @param:JsonProperty("refreshToken")
    val refreshToken: String,
)