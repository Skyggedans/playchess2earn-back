package com.playchess2earn.chess.chat

import com.playchess2earn.chess.chat.dto.ChatQuoteDto
import com.playchess2earn.chess.chat.dto.StompChatMessageDto
import com.playchess2earn.chess.user.UserMapper
import org.mapstruct.InjectionStrategy
import org.mapstruct.Mapper
import org.mapstruct.Mapping
import org.mapstruct.MappingConstants
import org.mapstruct.ReportingPolicy


@Mapper(
    componentModel = MappingConstants.ComponentModel.SPRING,
    injectionStrategy = InjectionStrategy.CONSTRUCTOR,
    unmappedTargetPolicy = ReportingPolicy.IGNORE,
    uses = [UserMapper::class]
)
interface ChatMapper {
    // The game is carried by the subscription context, so it is left out of the
    // per-message payload to keep the broadcast lean. The quoted message is
    // collapsed to a compact sender/text snapshot.
    @Mapping(target = "game", ignore = true)
    @Mapping(target = "quote", source = "replyTo")
    fun mapToStompDto(message: ChatMessage): StompChatMessageDto

    fun mapToStompDto(message: StompChatMessageDto): StompChatMessageDto
    fun mapToEntity(dto: StompChatMessageDto): ChatMessage

    @Mapping(target = "who", source = "fromUser.nickname")
    @Mapping(target = "text", source = "content")
    fun mapToQuote(message: ChatMessage?): ChatQuoteDto?
}
