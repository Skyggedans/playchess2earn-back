package com.playchess2earn.chess.dto.stomp

import com.fasterxml.jackson.annotation.JsonFormat
import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import com.playchess2earn.chess.enums.NotificationType
import java.util.*

@JsonInclude(JsonInclude.Include.NON_NULL)
data class StompNotificationDto(
    @JsonProperty("id")
    val id: Long,

    @JsonProperty("t")
    val type: NotificationType,

    @JsonProperty("ca")
    @JsonFormat(shape = JsonFormat.Shape.STRING)
    val createdAt: Date,

    @JsonProperty("m")
    val message: String? = null,

    @JsonProperty("l")
    val lobbyGame: StompLobbyGameDto? = null,

    @JsonProperty("fu")
    val fromUser: StompUserDto? = null,

    @JsonProperty("tu")
    val toUser: StompUserDto,

    @JsonProperty("r")
    val read: Boolean,
)