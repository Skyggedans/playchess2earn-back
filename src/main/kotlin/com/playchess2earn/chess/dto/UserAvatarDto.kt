package com.playchess2earn.chess.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty

@JsonInclude(JsonInclude.Include.NON_NULL)
data class UserAvatarDto(
    @JsonProperty("avatarUrl")
    val avatarUrl: String? = null,
)