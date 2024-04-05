package com.playchess2earn.chess.exception;

import com.playchess2earn.chess.dto.stomp.StompGameDto;

import lombok.AllArgsConstructor;
import lombok.Getter;


@Getter
@AllArgsConstructor
public class GameExceptionDto {

    private int code;

    private String message;

    private StompGameDto game;

}
