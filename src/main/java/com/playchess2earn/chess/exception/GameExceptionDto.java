package com.playchess2earn.chess.exception;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.playchess2earn.chess.dto.GameDto;
import lombok.AllArgsConstructor;
import lombok.Getter;


@Getter
@AllArgsConstructor
public class GameExceptionDto {

    private int code;

    private String message;

    private GameDto game;

}
