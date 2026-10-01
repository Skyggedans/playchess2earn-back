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
    uses = [UserMapper::class],
)
abstract class ChatMapper {
    // The game is carried by the subscription context, so it is left out of the
    // per-message payload to keep the broadcast lean. The quoted message is
    // collapsed to a compact sender/text snapshot.
    @Mapping(target = "game", ignore = true)
    @Mapping(target = "quote", source = "replyTo")
    abstract fun mapToStompDto(message: ChatMessage): StompChatMessageDto

    abstract fun mapToStompDto(message: StompChatMessageDto): StompChatMessageDto

    abstract fun mapToEntity(dto: StompChatMessageDto): ChatMessage

    /**
     * The quote a reply carries, and none at all from a hidden message.
     *
     * The history queries drop a message a GUILTY CHAT_ABUSE verdict hid, but
     * a reply to it is not hidden, and its quote copied the text regardless:
     * every history read and every broadcast served the convicted line as
     * `q.text` (EG-497). No placeholder either — "message removed" would
     * announce the removal to a room EG-214 deliberately tells nothing. An
     * overturned verdict unhides the message and the quotes come back by
     * themselves; the text itself was never touched.
     *
     * Written by hand, which is why this is an abstract class: MapStruct
     * implements every abstract method itself, and its implementation of this
     * one copied `content` without looking at `hidden`.
     */
    fun mapToQuote(message: ChatMessage?): ChatQuoteDto? =
        message
            ?.takeUnless { it.hidden }
            ?.let { ChatQuoteDto(who = it.fromUser?.nickname, text = it.content) }
}
