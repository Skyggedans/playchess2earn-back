package com.playchess2earn.chess.mapper;

import org.mapstruct.Mapper;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

import com.playchess2earn.chess.dto.NotificationDto;
import com.playchess2earn.chess.entity.Notification;

@Mapper(
        componentModel = MappingConstants.ComponentModel.SPRING,
        unmappedTargetPolicy = ReportingPolicy.IGNORE
)
public interface NotificationMapper {

    NotificationDto mapToDto(Notification notification);

    Notification mapToEntity(NotificationDto notificationDto);

}
