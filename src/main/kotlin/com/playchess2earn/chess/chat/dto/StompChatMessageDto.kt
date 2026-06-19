package com.playchess2earn.chess.chat.dto

import com.fasterxml.jackson.annotation.JsonFormat
import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonTypeName
import com.fasterxml.jackson.annotation.JsonProperty
import com.playchess2earn.chess.chat.ChatMessageType
import com.playchess2earn.chess.game.dto.StompGameDto
import com.playchess2earn.chess.user.dto.StompUserDto
import java.util.*


@JsonTypeName("StompChatMessageDto")
@JsonInclude(JsonInclude.Include.NON_NULL)
data class StompChatMessageDto(
    @param:JsonProperty("id")
    val id: UUID,

    @param:JsonProperty("t")
    val type: ChatMessageType,

    @param:JsonProperty("c")
    val content: String? = null,

    @param:JsonProperty("ca")
    @param:JsonFormat(shape = JsonFormat.Shape.STRING)
    val createdAt: Date,

    @param:JsonProperty("g")
    val game: StompGameDto? = null,

    @param:JsonProperty("fu")
    val fromUser: StompUserDto? = null,

    @param:JsonProperty("tu")
    val toUser: StompUserDto? = null,

    @param:JsonProperty("q")
    val quote: ChatQuoteDto? = null,

    @param:JsonProperty("sc")
    val systemCode: String? = null,

    @param:JsonProperty("sp")
    @get:JsonInclude(JsonInclude.Include.NON_EMPTY)
    val params: Map<String, String> = emptyMap(),

    @param:JsonProperty("r")
    val read: Boolean,
)