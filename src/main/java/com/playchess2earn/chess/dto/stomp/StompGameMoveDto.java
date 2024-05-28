package com.playchess2earn.chess.dto.stomp;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import lombok.Data;

@Data
@JsonInclude(JsonInclude.Include.NON_NULL)
public class StompGameMoveDto {
    
    @JsonProperty("f")
    private String fromSquare;
    
    @JsonProperty("t")
    private String toSquare;
    
    @JsonProperty("s")
    private String san;

    @JsonProperty("u")
    private String uci;
    
    @JsonProperty("tm")
    private Long time;
    
    @JsonProperty("p")
    private Character promotion;

    @JsonProperty("d")
    private Boolean isDrop;

    @JsonProperty("n")
    private Integer number;

}
