package com.playchess2earn.chess.mapper

import com.playchess2earn.chess.dto.stomp.StompNotificationDto
import com.playchess2earn.chess.entity.Notification
import org.mapstruct.Mapper
import org.mapstruct.MappingConstants
import org.mapstruct.ReportingPolicy

@Mapper(
    componentModel = MappingConstants.ComponentModel.SPRING,
    unmappedTargetPolicy = ReportingPolicy.IGNORE,
    uses = [GameMapper::class, UserMapper::class, LobbyMapper::class]
)
interface NotificationMapper {
    fun mapToStompDto(notification: Notification): StompNotificationDto
    fun mapToEntity(notificationDto: StompNotificationDto): Notification
}