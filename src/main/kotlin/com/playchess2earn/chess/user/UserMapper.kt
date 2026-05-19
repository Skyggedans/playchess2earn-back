package com.playchess2earn.chess.user

import com.playchess2earn.chess.user.dto.StompUserDto
import com.playchess2earn.chess.user.dto.UserDto
import org.mapstruct.Mapper
import org.mapstruct.MappingConstants
import org.mapstruct.ReportingPolicy


@Mapper(componentModel = MappingConstants.ComponentModel.SPRING, unmappedTargetPolicy = ReportingPolicy.IGNORE)
interface UserMapper {
    fun mapToDto(user: User): UserDto
    fun mapToStompDto(user: User): StompUserDto
    fun mapToStompDto(user: UserDto): StompUserDto
    fun mapToEntity(dto: UserDto): User
    fun mapToEntity(dto: StompUserDto): User
}