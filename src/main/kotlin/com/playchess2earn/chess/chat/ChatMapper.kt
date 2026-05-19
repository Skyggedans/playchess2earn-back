package com.playchess2earn.chess.chat

import com.playchess2earn.chess.chat.dto.StompChatMessageDto
import org.mapstruct.Mapper
import org.mapstruct.MappingConstants
import org.mapstruct.ReportingPolicy


@Mapper(componentModel = MappingConstants.ComponentModel.SPRING, unmappedTargetPolicy = ReportingPolicy.IGNORE)
interface ChatMapper {
    fun mapToStompDto(message: ChatMessage): StompChatMessageDto
    fun mapToStompDto(message: StompChatMessageDto): StompChatMessageDto
    fun mapToEntity(dto: StompChatMessageDto): ChatMessage
}