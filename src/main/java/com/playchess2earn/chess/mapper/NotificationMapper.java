package com.playchess2earn.chess.mapper;

import org.mapstruct.Mapper;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

import com.playchess2earn.chess.dto.stomp.StompNotificationDto;
import com.playchess2earn.chess.entity.Notification;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING, unmappedTargetPolicy = ReportingPolicy.IGNORE, uses = {
        GameMapper.class, UserMapper.class, LobbyMapper.class })
public interface NotificationMapper {

    StompNotificationDto mapToStompDto(Notification notification);

    Notification mapToEntity(StompNotificationDto notificationDto);

}
