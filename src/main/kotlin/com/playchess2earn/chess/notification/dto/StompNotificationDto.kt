package com.playchess2earn.chess.notification.dto

import com.fasterxml.jackson.annotation.JsonFormat
import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonTypeName
import com.fasterxml.jackson.annotation.JsonProperty
import com.playchess2earn.chess.notification.NotificationType
import com.playchess2earn.chess.lobby.dto.StompLobbyGameDto
import com.playchess2earn.chess.user.dto.StompUserDto
import java.util.*


@JsonTypeName("StompNotificationDto")
@JsonInclude(JsonInclude.Include.NON_NULL)
data class StompNotificationDto(
    @param:JsonProperty("id")
    val id: Long,

    @param:JsonProperty("t")
    val type: NotificationType,

    @param:JsonProperty("ca")
    @param:JsonFormat(shape = JsonFormat.Shape.STRING)
    val createdAt: Date,

    @param:JsonProperty("m")
    val message: String? = null,

    @param:JsonProperty("l")
    val lobbyGame: StompLobbyGameDto? = null,

    @param:JsonProperty("fu")
    val fromUser: StompUserDto? = null,

    @param:JsonProperty("tu")
    val toUser: StompUserDto,

    @param:JsonProperty("r")
    val read: Boolean,
)