package com.playchess2earn.chess.dto.stomp;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.playchess2earn.chess.enums.GameSide;
import com.playchess2earn.chess.enums.GameStatus;

import lombok.Data;

@Data
@JsonInclude(JsonInclude.Include.NON_NULL)
public class StompGameShortDto {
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
    private StompGameMoveDto lastMove;

    @JsonProperty("on")
    private String offerNickname;

    @JsonProperty("s")
    private GameStatus status;

    @JsonProperty("c")
    private GameSide currentSide;

    @JsonProperty("w")
    private GameSide winnerSide;

    @JsonProperty("tp")
    private Integer timesPlayed;

    @JsonProperty("ro")
    private Boolean rematchOffered;
}
