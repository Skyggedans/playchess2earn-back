package com.playchess2earn.chess.notification.dto

import com.fasterxml.jackson.annotation.JsonFormat
import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonTypeName
import com.fasterxml.jackson.annotation.JsonProperty
import com.playchess2earn.chess.notification.NotificationPriority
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

    /**
     * The band the client styles the row by — derived from [type], never
     * stored. See [NotificationPriority].
     */
    @param:JsonProperty("p")
    val priority: NotificationPriority,

    /**
     * Where tapping the row takes the user, as a client route path.
     *
     * Composed server-side (`NotificationService.linkFor`) for the same reason
     * the notification email's `ctaUrl` is: the destination for a type is one
     * decision, and duplicating the table in the client leaves the two to drift
     * every time a route changes. Always populated — falls back to `/`.
     */
    @param:JsonProperty("u")
    val link: String,
)