package com.playchess2earn.chess.exception

import org.springframework.dao.DataIntegrityViolationException
import org.springframework.http.*
import org.springframework.web.bind.MethodArgumentNotValidException
import org.springframework.web.bind.annotation.ControllerAdvice
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.context.request.WebRequest
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler
import java.util.function.Consumer

@ControllerAdvice
class ControllerAdvise : ResponseEntityExceptionHandler() {
    override fun handleMethodArgumentNotValid(
        ex: MethodArgumentNotValidException,
        headers: HttpHeaders,
        status: HttpStatusCode,
        request: WebRequest,
    ): ResponseEntity<Any>? {
        val fieldsErrors: MutableList<String> = ArrayList()

        ex.fieldErrors.forEach(Consumer { error ->
            fieldsErrors.add(error.field + "." + error.defaultMessage)
        })

        val apiExceptionDto = ApiExceptionDto(HttpStatus.BAD_REQUEST.value(), "Bad request", fieldsErrors)

        return ResponseEntity
            .status(HttpStatus.BAD_REQUEST)
            .contentType(MediaType.APPLICATION_JSON)
            .body(apiExceptionDto)
    }

    @ExceptionHandler(ApiException::class)
    fun handleRestException(exception: ApiException): ResponseEntity<Any> {
        val apiExceptionDto = ApiExceptionDto(
            exception.code, exception.message!!
        )

        return ResponseEntity
            .status(HttpStatus.valueOf(exception.code))
            .contentType(MediaType.APPLICATION_JSON)
            .body(apiExceptionDto)
    }

    @ExceptionHandler(DataIntegrityViolationException::class)
    fun handleDataIntegrityViolationException(exception: DataIntegrityViolationException): ResponseEntity<Any> {
        val apiExceptionDto = ApiExceptionDto(
            HttpStatus.BAD_REQUEST.value(), exception.message!!
        )

        return ResponseEntity
            .status(HttpStatus.BAD_REQUEST.value())
            .contentType(MediaType.APPLICATION_JSON)
            .body(apiExceptionDto)
    }
}