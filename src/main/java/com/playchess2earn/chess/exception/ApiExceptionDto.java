package com.playchess2earn.chess.exception;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Getter;

import java.util.List;

@Getter
public class ApiExceptionDto {

    private int code;

    private String message;

    private List<String>  fieldErrors;

    public ApiExceptionDto(int code, String message, List<String> fieldErrors) {
        this.code = code;
        this.message = message;
        this.fieldErrors = fieldErrors;
    }

    public ApiExceptionDto(int code, String message) {
        this.code = code;
        this.message = message;
        this.fieldErrors = null;
    }
}
