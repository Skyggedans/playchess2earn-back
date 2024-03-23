package com.playchess2earn.chess.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.github.bhlangonijr.chesslib.Side;
import com.playchess2earn.chess.enums.GameStatus;

import lombok.Data;

@Data
@JsonInclude(JsonInclude.Include.NON_NULL)
public class GameShortDto {
    
    private Integer whitePlayerTime;
    
    private Integer blackPlayerTime;
    
    private Integer halfMoves;
    
    private Integer fullMoves;
    
    private GameMoveDto lastMove;

    private String offerNickname;
    
    private GameStatus status;
    
    private Side currentSide;
    
    private Side winnerSide;
        
    private Integer timesPlayed;

    private Boolean rematchOffered;

}
