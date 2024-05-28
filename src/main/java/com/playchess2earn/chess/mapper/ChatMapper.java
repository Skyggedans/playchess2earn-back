package com.playchess2earn.chess.mapper;

import org.mapstruct.Mapper;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

import com.playchess2earn.chess.dto.stomp.StompChatMessageDto;
import com.playchess2earn.chess.entity.ChatMessage;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING, unmappedTargetPolicy = ReportingPolicy.IGNORE)
public interface ChatMapper {

    StompChatMessageDto mapToStompDto(ChatMessage message);

    ChatMessage mapToEntity(StompChatMessageDto dto);

}
