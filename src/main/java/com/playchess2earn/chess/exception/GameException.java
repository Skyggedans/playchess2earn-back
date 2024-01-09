package com.playchess2earn.chess.exception;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.playchess2earn.chess.dto.GameDto;
import lombok.AllArgsConstructor;
import lombok.Getter;


@Getter
@AllArgsConstructor
public class GameException extends RuntimeException {

    @JsonProperty("destination")
    private String destination;

    @JsonProperty("code")
    private int code;

    @JsonProperty("message")
    private String message;

    @JsonProperty("game")
    private GameDto game;

}
