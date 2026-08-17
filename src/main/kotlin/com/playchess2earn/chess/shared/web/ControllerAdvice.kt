package com.playchess2earn.chess.shared.web

import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.exception.ApiExceptionDto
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
class ControllerAdvice(
    private val socket: SimpMessagingTemplate,
) : ResponseEntityExceptionHandler() {
    override fun handleMethodArgumentNotValid(
        ex: MethodArgumentNotValidException,
        headers: HttpHeaders,
        status: HttpStatusCode,
        request: WebRequest,
    ): ResponseEntity<Any>? {
        val fieldsErrors: MutableList<String> = ArrayList()

        ex.fieldErrors.forEach(
            Consumer { error ->
                fieldsErrors.add(error.field + "." + error.defaultMessage)
            },
        )

        val apiExceptionDto =
            ApiExceptionDto(HttpStatus.BAD_REQUEST.value(), "Bad request", fieldsErrors)

        return ResponseEntity
            .status(HttpStatus.BAD_REQUEST)
            .contentType(MediaType.APPLICATION_JSON)
            .body(apiExceptionDto)
    }

    @ExceptionHandler(ApiException::class)
    fun handleRestException(exception: ApiException): ResponseEntity<Any> {
        val apiExceptionDto =
            ApiExceptionDto(
                exception.statusCode.value(),
                exception.message,
            )

        return ResponseEntity
            .status(exception.statusCode)
            .contentType(MediaType.APPLICATION_JSON)
            .body(apiExceptionDto)
    }

    /**
     * A failed `require(...)`/`IllegalArgumentException` is a rejected input, not
     * a server fault — answer 400 rather than letting it fall through to the
     * ERROR dispatch, where it used to come back to the client as a 401.
     */
    @ExceptionHandler(IllegalArgumentException::class)
    fun handleIllegalArgumentException(exception: IllegalArgumentException): ResponseEntity<Any> {
        val apiExceptionDto =
            ApiExceptionDto(
                HttpStatus.BAD_REQUEST.value(),
                exception.message ?: "Bad request",
            )

        return ResponseEntity
            .status(HttpStatus.BAD_REQUEST)
            .contentType(MediaType.APPLICATION_JSON)
            .body(apiExceptionDto)
    }

    @ExceptionHandler(DataIntegrityViolationException::class)
    fun handleDataIntegrityViolationException(exception: DataIntegrityViolationException): ResponseEntity<Any> {
        val apiExceptionDto =
            ApiExceptionDto(
                HttpStatus.BAD_REQUEST.value(),
                exception.message!!,
            )

        return ResponseEntity
            .status(HttpStatus.BAD_REQUEST.value())
            .contentType(MediaType.APPLICATION_JSON)
            .body(apiExceptionDto)
    }

    /**
     * Publish a refused STOMP command where the exception says it belongs.
     *
     * The suffix used to be appended here, on top of subclasses that had
     * already baked it into their destination, so every error landed one
     * segment deeper than any client subscribes and none was ever delivered.
     * The topic is now the exception's to decide — see
     * [StompException.errorDestination] — which is also what lets a chat
     * refusal go to one sender rather than to a whole room.
     */
    @MessageExceptionHandler
    fun handleMessageException(
        exception: StompException,
        headerAccessor: SimpMessageHeaderAccessor,
        source: Message<*>,
    ) {
        socket.convertAndSend(
            exception.errorDestination,
            StompExceptionDto(exception.code.name, exception.message),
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
