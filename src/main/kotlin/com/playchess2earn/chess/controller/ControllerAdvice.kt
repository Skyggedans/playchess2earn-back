package com.playchess2earn.chess.controller

import com.playchess2earn.chess.dto.StompExceptionDto
import com.playchess2earn.chess.exception.ApiException
import com.playchess2earn.chess.exception.ApiExceptionDto
import com.playchess2earn.chess.exception.StompException
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.http.*
import org.springframework.messaging.Message
import org.springframework.messaging.handler.annotation.MessageExceptionHandler
import org.springframework.messaging.simp.SimpMessageHeaderAccessor
import org.springframework.messaging.simp.SimpMessagingTemplate
import org.springframework.web.bind.MethodArgumentNotValidException
import org.springframework.web.bind.annotation.ControllerAdvice
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.context.request.WebRequest
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler
import java.util.function.Consumer

@ControllerAdvice
class ControllerAdvise(
    private val socket: SimpMessagingTemplate
//    @Qualifier("clientOutboundChannel") private val clientOutboundChannel: MessageChannel
) : ResponseEntityExceptionHandler() {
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

        val apiExceptionDto =
            ApiExceptionDto(HttpStatus.BAD_REQUEST.value(), "Bad request", fieldsErrors)

        return ResponseEntity
            .status(HttpStatus.BAD_REQUEST)
            .contentType(MediaType.APPLICATION_JSON)
            .body(apiExceptionDto)
    }

    @ExceptionHandler(ApiException::class)
    fun handleRestException(exception: ApiException): ResponseEntity<Any> {
        val apiExceptionDto = ApiExceptionDto(
            exception.statusCode.value(), exception.message
        )

        return ResponseEntity
            .status(exception.statusCode)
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

    @MessageExceptionHandler
    fun handleMessageException(
        exception: StompException,
        headerAccessor: SimpMessageHeaderAccessor,
        source: Message<*>
    ) {
        socket.convertAndSend(
            "${exception.destination}/errors",
            StompExceptionDto(exception.code.name, exception.message)
        )
    }

//    @MessageExceptionHandler
//    fun handleMessageException(
//        exception: StompException,
//        headerAccessor: SimpMessageHeaderAccessor,
//        source: Message<*>
//    ) {
//        StompHeaderAccessor
//            .create(StompCommand.ERROR)
//            .apply {
//                sessionId = headerAccessor.getHeader("simpSessionId") as String
//                destination = exception.destination
//                message = exception.code.name
//                setContentType(MimeTypeUtils.TEXT_PLAIN)
//                setLeaveMutable(true)
//            }.let {
//                val payload = exception.message?.toByteArray() ?: byteArrayOf()
//                val message = MessageBuilder.createMessage(payload, it.messageHeaders)
//
//                clientOutboundChannel.send(message)
//            }
//    }
}