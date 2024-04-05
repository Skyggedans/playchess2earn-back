package com.playchess2earn.chess.mapper;

import org.mapstruct.Mapper;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

import com.playchess2earn.chess.dto.UserDto;
import com.playchess2earn.chess.dto.stomp.StompUserDto;
import com.playchess2earn.chess.entity.User;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING, unmappedTargetPolicy = ReportingPolicy.IGNORE)
public interface UserMapper {

    UserDto mapToDto(User user);

    StompUserDto mapToStompDto(User user);

    User mapToEntity(UserDto dto);

    User mapToEntity(StompUserDto dto);

}
