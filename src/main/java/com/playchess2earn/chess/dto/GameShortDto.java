package com.playchess2earn.chess.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.github.bhlangonijr.chesslib.Side;
import com.playchess2earn.chess.enums.GameStatus;

import lombok.Data;

@Data
@JsonInclude(JsonInclude.Include.NON_NULL)
public class GameShortDto {
    
    private String id;

    @JsonProperty("f")
    private String fen;

    @JsonProperty("wt")
    private Integer whitePlayerTime;
    
    @JsonProperty("bt")
    private Integer blackPlayerTime;
    
    @JsonProperty("hm")
    private Integer halfMoves;
    
    @JsonProperty("fm")
    private Integer fullMoves;
    
    @JsonProperty("lm")
    private GameMoveDto lastMove;

    @JsonProperty("on")
    private String offerNickname;
    
    @JsonProperty("s")
    private GameStatus status;
    
    @JsonProperty("c")
    private Side currentSide;
    
    @JsonProperty("w")
    private Side winnerSide;
        
    @JsonProperty("tp")
    private Integer timesPlayed;

    @JsonProperty("ro")
    private Boolean rematchOffered;

}
