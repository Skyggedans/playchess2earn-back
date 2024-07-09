package com.playchess2earn.chess.mapper

import com.playchess2earn.chess.dto.UserDto
import com.playchess2earn.chess.dto.stomp.StompUserDto
import com.playchess2earn.chess.entity.User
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