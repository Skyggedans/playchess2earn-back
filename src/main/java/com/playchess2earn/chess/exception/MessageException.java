package com.playchess2earn.chess.exception;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.AllArgsConstructor;
import lombok.Getter;


@Getter
@AllArgsConstructor
public class MessageException extends RuntimeException {

    private int code;

    private String message;

}
