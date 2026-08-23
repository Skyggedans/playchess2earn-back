package com.playchess2earn.chess.user

import com.playchess2earn.chess.user.dto.StompUserDto
import com.playchess2earn.chess.user.dto.UserDto
import org.mapstruct.Mapper
import org.mapstruct.Mapping
import org.mapstruct.MappingConstants
import org.mapstruct.ReportingPolicy


@Mapper(componentModel = MappingConstants.ComponentModel.SPRING, unmappedTargetPolicy = ReportingPolicy.IGNORE)
interface UserMapper {
    /**
     * The REST projection of a user.
     *
     * `email` is ignored here too -- see [UserDto.email]. This mapping feeds
     * public surfaces (`GET /user/{nickname}`, the nested players on a lobby
     * row), so the address is added back by the `/user/@me` paths rather than
     * being mapped by name into every one of them.
     */
    @Mapping(target = "email", ignore = true)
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
