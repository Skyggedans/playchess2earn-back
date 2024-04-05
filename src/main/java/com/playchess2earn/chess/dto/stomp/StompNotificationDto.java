package com.playchess2earn.chess.dto.stomp;

import java.util.Date;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.playchess2earn.chess.enums.NotificationType;

import lombok.Data;

@Data
@JsonInclude(JsonInclude.Include.NON_NULL)
public class StompNotificationDto {

    private Long id;

    @JsonProperty("t")
    private NotificationType type;

    @JsonProperty("ca")
    private Date createdAt;

    @JsonProperty("m")
    private String message;

    @JsonProperty("l")
    private StompLobbyGameDto lobbyGame;

    @JsonProperty("fu")
    private StompUserDto fromUser;
    
    @JsonProperty("tu")
    private StompUserDto toUser;

    @JsonProperty("r")
    private boolean read;

}
