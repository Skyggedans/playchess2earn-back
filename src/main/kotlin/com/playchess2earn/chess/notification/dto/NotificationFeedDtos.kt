package com.playchess2earn.chess.notification.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import org.springframework.data.domain.Page


/**
 * A page of the inbox feed. Wraps [Page] under a `page` key, mirroring
 * `PlayersResponseDto` so the client reuses its generic `PageModel<T>`.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
data class NotificationFeedDto(
    @param:JsonProperty("page")
    val page: Page<StompNotificationDto>,
)

/** The bell badge count, as an object so the shape can grow. */
data class UnreadCountDto(
    @param:JsonProperty("count")
    val count: Long,
)
