package com.playchess2earn.chess.mapper;

import com.playchess2earn.chess.dto.UserDto;
import com.playchess2earn.chess.entity.User;
import org.mapstruct.Mapper;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

@Mapper(
        componentModel = MappingConstants.ComponentModel.SPRING,
        unmappedTargetPolicy = ReportingPolicy.IGNORE
)
public interface UserMapper {

    UserDto mapToDto(User user);

    User mapToUser(UserDto dto);

}
