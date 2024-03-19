package com.playchess2earn.chess.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.playchess2earn.chess.enums.GameTimeLimit;
import lombok.Getter;
import lombok.Setter;

import java.util.List;

@Getter
@Setter
@JsonInclude(JsonInclude.Include.NON_NULL)
public class GameDto extends GameShortDto {

    private String id;

    @JsonProperty("wp")
    private String whitePlayerNickname;
    
    @JsonProperty("bp")
    private String blackPlayerNickname;
    
    @JsonProperty("ws")
    private Integer whitePlayerScore;
    
    @JsonProperty("bs")
    private Integer blackPlayerScore;
    
    @JsonProperty("m")
    private List<GameMoveDto> moves;
    
    @JsonProperty("tl")
    private GameTimeLimit timeLimit;
    
    @JsonProperty("l")
    private LobbyGameDto lobby;

}
