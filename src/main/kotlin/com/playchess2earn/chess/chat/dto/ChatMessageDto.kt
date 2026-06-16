package com.playchess2earn.chess.chat.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty


@JsonInclude(JsonInclude.Include.NON_NULL)
data class ChatMessageDto(
    @param:JsonProperty("username")
    val username: String? = null,

    @param:JsonProperty("message")
    val message: String? = null,

    @param:JsonProperty("replyToId")
    val replyToId: String? = null,
)
