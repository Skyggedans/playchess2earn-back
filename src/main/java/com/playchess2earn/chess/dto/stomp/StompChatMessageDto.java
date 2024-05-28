package com.playchess2earn.chess.dto.stomp;

import java.util.Date;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.playchess2earn.chess.enums.ChatMessageType;

import lombok.Data;

@Data
@JsonInclude(JsonInclude.Include.NON_NULL)
public class StompChatMessageDto {

    private Long id;

    @JsonProperty("t")
    private ChatMessageType type;

    @JsonProperty("c")
    private String content;

    @JsonProperty("ca")
    private Date createdAt;

    @JsonProperty("g")
    private StompGameDto game;

    @JsonProperty("fu")
    private StompUserDto fromUser;
    
    @JsonProperty("tu")
    private StompUserDto toUser;

    @JsonProperty("r")
    private boolean read;

}
