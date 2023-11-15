package com.playchess2earn.chess.exception;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Getter;

@Getter
public class ApiExceptionDto {

    @JsonProperty("code")
    private int code;

    @JsonProperty("message")
    private String message;

    public ApiExceptionDto(int code, String message) {
        this.code = code;
        this.message = message;
    }

}
