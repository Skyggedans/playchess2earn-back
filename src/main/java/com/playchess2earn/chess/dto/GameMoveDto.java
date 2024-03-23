package com.playchess2earn.chess.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import lombok.Data;

@Data
@JsonInclude(JsonInclude.Include.NON_NULL)
public class GameMoveDto {
    
    private String fromSquare;
    
    private String toSquare;
    
    private String sanSymbol;
    
    private String san;

    private Long time;
    
    private String uci;
    
    private String promotion;
}
