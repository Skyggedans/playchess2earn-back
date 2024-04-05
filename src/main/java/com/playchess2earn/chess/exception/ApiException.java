package com.playchess2earn.chess.exception;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Getter;

@Getter
public class ApiException extends RuntimeException {

    private int code;

    private String message;

    public ApiException(int code, String message) {
        this.code = code;
        this.message = message;
    }

}
