package com.playchess2earn.chess.notification

import com.playchess2earn.chess.lobby.LobbyMapper
import com.playchess2earn.chess.notification.dto.StompNotificationDto
import com.playchess2earn.chess.user.UserMapper
import org.mapstruct.InjectionStrategy
import org.mapstruct.Mapper
import org.mapstruct.MappingConstants
import org.mapstruct.ReportingPolicy


@Mapper(
    componentModel = MappingConstants.ComponentModel.SPRING,
    injectionStrategy = InjectionStrategy.CONSTRUCTOR,
    unmappedTargetPolicy = ReportingPolicy.IGNORE,
    uses = [UserMapper::class, LobbyMapper::class]
)
interface NotificationMapper {
    fun mapToStompDto(notification: Notification): StompNotificationDto
    fun mapToEntity(notificationDto: StompNotificationDto): Notification
}