package com.playchess2earn.chess.dto.stomp

import com.fasterxml.jackson.annotation.JsonFormat
import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import com.playchess2earn.chess.enums.ChatMessageType
import java.util.*

@JsonInclude(JsonInclude.Include.NON_NULL)
data class StompChatMessageDto(
    @JsonProperty("id")
    val id: Long,

    @JsonProperty("t")
    val type: ChatMessageType,

    @JsonProperty("c")
    val content: String? = null,

    @JsonProperty("ca")
    @JsonFormat(shape = JsonFormat.Shape.STRING)
    val createdAt: Date,

    @JsonProperty("g")
    val game: StompGameDto? = null,

    @JsonProperty("fu")
    val fromUser: StompUserDto? = null,

    @JsonProperty("tu")
    val toUser: StompUserDto,

    @JsonProperty("r")
    val read: Boolean,
)