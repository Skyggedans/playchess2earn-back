package com.playchess2earn.chess.dto;

import java.util.Date;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.playchess2earn.chess.enums.NotificationType;

import lombok.Data;

@Data
public class NotificationDto {

    private Long id;

    @JsonProperty("t")
    private NotificationType type;

    @JsonProperty("ca")
    private Date createdAt;

    @JsonProperty("m")
    private String message;

    @JsonProperty("l")
    private LobbyGameDto lobbyGame;

    @JsonProperty("fu")
    private UserDto fromUser;
    
    @JsonProperty("tu")
    private UserDto toUser;

    @JsonProperty("r")
    private boolean read;

}
