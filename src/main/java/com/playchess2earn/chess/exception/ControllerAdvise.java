package com.playchess2earn.chess.exception;

import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

@Slf4j
@ControllerAdvice
public class ControllerAdvise extends ResponseEntityExceptionHandler {

    protected ResponseEntity<Object> handleMethodArgumentNotValid(MethodArgumentNotValidException ex,
                                                                  HttpHeaders headers,
                                                                  HttpStatus status,
                                                                  WebRequest request) {
        log.error(ex.getMessage(), ex);
        ApiExceptionDto apiExceptionDto = new ApiExceptionDto(400, "Bad request");

        return ResponseEntity
                .status(HttpStatus.BAD_REQUEST)
                .contentType(MediaType.APPLICATION_JSON)
                .body(apiExceptionDto);
    }

    @ExceptionHandler(ApiException.class)
    public ResponseEntity<Object> handleRestException(ApiException exception) {
        logException(exception);
        ApiExceptionDto apiExceptionDto = new ApiExceptionDto(exception.getCode(), exception.getMessage());
        return ResponseEntity
                .status(HttpStatus.valueOf(exception.getCode()))
                .contentType(MediaType.APPLICATION_JSON)
                .body(apiExceptionDto);
    }

    private void logException(ApiException exception) {
        if (HttpStatus.valueOf(exception.getCode()).is5xxServerError()) {
            log.error(exception.getMessage(), exception);
        } else {
            log.warn(exception.getMessage());
        }
    }
}
