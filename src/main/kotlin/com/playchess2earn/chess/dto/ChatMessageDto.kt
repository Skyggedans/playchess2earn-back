package com.playchess2earn.chess.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty

@JsonInclude(JsonInclude.Include.NON_NULL)
data class ChatMessage(
    @JsonProperty("username")
    val username: String? = null,

    @JsonProperty("message")
    val message: String? = null,
)
