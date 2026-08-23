package com.playchess2earn.chess.user

import com.playchess2earn.chess.user.dto.StompUserDto
import com.playchess2earn.chess.user.dto.UserDto
import org.mapstruct.Mapper
import org.mapstruct.Mapping
import org.mapstruct.MappingConstants
import org.mapstruct.ReportingPolicy


@Mapper(componentModel = MappingConstants.ComponentModel.SPRING, unmappedTargetPolicy = ReportingPolicy.IGNORE)
interface UserMapper {
    fun mapToDto(user: User): UserDto

    /**
     * The realtime projection of a user, as broadcast on the public topics.
     *
     * `email` is ignored on purpose -- see [StompUserDto.email]. Both overloads
     * need the annotation: MapStruct matches by name, so either one would carry
     * the address through on its own.
     */
    @Mapping(target = "email", ignore = true)
    fun mapToStompDto(user: User): StompUserDto

    @Mapping(target = "email", ignore = true)
    fun mapToStompDto(user: UserDto): StompUserDto

    fun mapToEntity(dto: UserDto): User

    fun mapToEntity(dto: StompUserDto): User
}
