package com.playchess2earn.chess.notification

import com.playchess2earn.chess.lobby.LobbyMapper
import com.playchess2earn.chess.notification.dto.StompNotificationDto
import com.playchess2earn.chess.user.UserMapper
import org.springframework.stereotype.Component


/**
 * Notification entity → wire DTO.
 *
 * Deliberately **not** a MapStruct mapper any more. Two of the DTO's fields are
 * not properties of the entity at all: `priority` is derived from the type, and
 * `link` from the type plus whichever of `lobbyGame` / `targetId` / `fromUser`
 * that type uses. MapStruct cannot compute either, and both are non-null
 * constructor parameters — where the failure mode is not a compile error but
 * the one this codebase has already paid for twice: a generated `…MapperImpl`
 * that quietly writes an empty or wrong value and ships (see
 * `LobbyMapper.mapToFilter`, and the non-null Kotlin DTO whose NPE surfaced as
 * a 401). A dozen lines of explicit copying is cheaper than that class of bug.
 *
 * The nested user/lobby DTOs still go through their own generated mappers.
 */
@Component
class NotificationMapper(
    private val userMapper: UserMapper,
    private val lobbyMapper: LobbyMapper,
) {
    fun mapToStompDto(notification: Notification): StompNotificationDto {
        val link = linkFor(notification)

        return StompNotificationDto(
            id = notification.id!!,
            type = notification.type,
            createdAt = notification.createdAt!!,
            message = notification.message,
            lobbyGame = notification.lobbyGame?.let { lobbyMapper.mapToStompDto(it) },
            fromUser = notification.fromUser?.let { userMapper.mapToStompDto(it) },
            toUser = userMapper.mapToStompDto(notification.toUser),
            read = notification.read,
            priority = notification.type.priority,
            link = link,
            meta = notification.meta,
            deadline = notification.deadlineAt?.toEpochMilli(),
            cta = ctaFor(notification.type, link),
        )
    }
}
