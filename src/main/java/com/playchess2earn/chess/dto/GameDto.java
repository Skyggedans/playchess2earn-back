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

    private String whitePlayerNickname;
    
    private String blackPlayerNickname;
    
    private Integer whitePlayerScore;
    
    private Integer blackPlayerScore;
    
    private List<GameMoveDto> moves;
    
    private GameTimeLimit timeLimit;
    
    private LobbyGameDto lobby;

}
