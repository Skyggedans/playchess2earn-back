package com.playchess2earn.chess.shared.web

import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.exception.ApiExceptionDto
import com.playchess2earn.chess.shared.exception.CodedApiException
import com.playchess2earn.chess.shared.exception.RateLimitedException
import com.playchess2earn.chess.shared.security.UserPrincipal
import jakarta.persistence.OptimisticLockException
import org.slf4j.LoggerFactory
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.dao.OptimisticLockingFailureException
import org.springframework.http.*
import org.springframework.security.authentication.BadCredentialsException
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.authentication.DisabledException
import org.springframework.security.core.AuthenticationException
import org.springframework.messaging.Message
import org.springframework.messaging.handler.annotation.MessageExceptionHandler
import org.springframework.messaging.simp.SimpMessageHeaderAccessor
import org.springframework.web.bind.MethodArgumentNotValidException
import org.springframework.web.bind.annotation.ControllerAdvice
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.context.request.WebRequest
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler
import java.util.function.Consumer

@ControllerAdvice
class ControllerAdvice(
    private val pushes: StompPushes,
) : ResponseEntityExceptionHandler() {
    // Not `ControllerAdvice::class`: the imported Spring annotation of that
    // name wins over this class, and every line went out under its name.
    private val log = LoggerFactory.getLogger(javaClass)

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
                // `reason`, not `message`: ResponseStatusException.message prefixes
                // the status onto the text, so this used to answer
                // `404 NOT_FOUND "User not found"` where the thrower wrote
                // "User not found".
                exception.reason ?: exception.message,
                null,
                (exception as? CodedApiException)?.code?.name,
                (exception as? CodedApiException)?.gameId,
            )

        return ResponseEntity
            .status(exception.statusCode)
            .contentType(MediaType.APPLICATION_JSON)
            .apply {
                // A 429 says when to come back (EG-695).
                if (exception is RateLimitedException) header(HttpHeaders.RETRY_AFTER, exception.retryAfter.seconds.toString())
            }.body(apiExceptionDto)
    }

    /**
     * Authentication failures raised INSIDE a controller -- in practice
     * `AuthController.login`, the only caller of `AuthenticationManager` in this
     * application. Failures raised in the filter chain never reach here; they go
     * to `JwtAuthenticationEntryPoint`.
     *
     * Bad credentials stay a bare 401 with no code: telling a caller "that
     * password was wrong for a real account" is a user-enumeration oracle, and
     * `/auth/login` deliberately avoids one today.
     *
     * A disabled account is different. The caller already proved the password,
     * so naming the reason leaks nothing -- and without it the client cannot
     * tell "closed account" from "wrong password" and shows the wrong screen.
     */
    @ExceptionHandler(AuthenticationException::class)
    fun handleAuthenticationException(exception: AuthenticationException): ResponseEntity<Any> =
        when (exception) {
            is DisabledException ->
                ResponseEntity
                    .status(HttpStatus.FORBIDDEN)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(
                        ApiExceptionDto(
                            HttpStatus.FORBIDDEN.value(),
                            "This account has been closed",
                            ApiErrorCode.ACCOUNT_DISABLED,
                        ),
                    )

            is BadCredentialsException ->
                ResponseEntity
                    .status(HttpStatus.UNAUTHORIZED)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(ApiExceptionDto(HttpStatus.UNAUTHORIZED.value(), "Unauthorized"))

            else ->
                ResponseEntity
                    .status(HttpStatus.UNAUTHORIZED)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(ApiExceptionDto(HttpStatus.UNAUTHORIZED.value(), "Unauthorized"))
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

    /**
     * A lost uniqueness race, answered as the conflict it is.
     *
     * This used to return `exception.message!!` verbatim, which put the Postgres
     * constraint name, the table and a fragment of SQL into a public response
     * body. It also answered 400, so a duplicate e-mail was indistinguishable
     * from a malformed one.
     *
     * Services check uniqueness up front and raise a [CodedApiException]; this
     * handler is the backstop for two concurrent writers, so it derives the same
     * code from the violated constraint rather than guessing.
     */
    @ExceptionHandler(DataIntegrityViolationException::class)
    fun handleDataIntegrityViolationException(exception: DataIntegrityViolationException): ResponseEntity<Any> {
        val constraint = exception.message?.lowercase().orEmpty()

        val code =
            when {
                "email" in constraint -> ApiErrorCode.EMAIL_TAKEN
                "nickname" in constraint -> ApiErrorCode.NICKNAME_TAKEN
                else -> null
            }

        val apiExceptionDto =
            ApiExceptionDto(
                HttpStatus.CONFLICT.value(),
                "That value is already taken",
                null,
                code?.name,
            )

        return ResponseEntity
            .status(HttpStatus.CONFLICT)
            .contentType(MediaType.APPLICATION_JSON)
            .body(apiExceptionDto)
    }

    /**
     * A row that changed under the request -- a forfeit claim racing the timer
     * sweep, say -- is a conflict, not a server fault. The game row and the
     * balance row both carry `@Version`; the first fails as jakarta's exception
     * (an explicit flush through the shared EntityManager), the second
     * Spring-translated through the repository proxy, hence both. The message
     * says nothing about the entity: reload and retry is all the client can do.
     */
    @ExceptionHandler(OptimisticLockException::class, OptimisticLockingFailureException::class)
    fun handleOptimisticLock(exception: Exception): ResponseEntity<Any> =
        ResponseEntity
            .status(HttpStatus.CONFLICT)
            .contentType(MediaType.APPLICATION_JSON)
            .body(
                ApiExceptionDto(
                    HttpStatus.CONFLICT.value(),
                    "The record changed while your request was in flight; reload and retry",
                ),
            )

    /**
     * A game that does not exist, asked for over REST: a 404 in the usual error
     * body, logged at DEBUG (EG-527). Crawlers and stale links ask, and so does
     * every client polling `GET /game/{id}` between a lobby accept and the
     * listener that writes the row -- the deploy canary and the e2e scripts,
     * by design. It used to reach Tomcat as an unhandled exception: a 500, and
     * an ERROR with the whole stack.
     *
     * A [StompException] is a refused STOMP command and carries no HTTP status.
     * Every other code is rethrown untouched, so it fails over REST as it
     * always has; over STOMP all of them, this one included, still go to
     * [handleMessageException].
     */
    @ExceptionHandler(StompException::class)
    fun handleStompExceptionOverRest(exception: StompException): ResponseEntity<Any> {
        if (exception.code != StompErrorCode.GAME_NOT_FOUND) throw exception

        log.debug("{} over REST: {}", exception.code, exception.destination)

        return ResponseEntity
            .status(HttpStatus.NOT_FOUND)
            .contentType(MediaType.APPLICATION_JSON)
            .body(ApiExceptionDto(HttpStatus.NOT_FOUND.value(), exception.message ?: "Game not found"))
    }

    /**
     * Publish a refused STOMP command where the exception says it belongs.
     *
     * The suffix used to be appended here, on top of subclasses that had
     * already baked it into their destination, so every error landed one
     * segment deeper than any client subscribes and none was ever delivered.
     * The topic is now the exception's to decide, given who sent the command —
     * see [StompException.errorDestinationFor] — which is what lets a chat
     * refusal go to one sender rather than to a whole room, and every game
     * refusal to the player who sent the command (EG-430).
     */
    @MessageExceptionHandler
    fun handleMessageException(
        exception: StompException,
        headerAccessor: SimpMessageHeaderAccessor,
        source: Message<*>,
    ) {
        val destination = exception.errorDestinationFor(senderIdOf(headerAccessor))

        if (destination == null) {
            log.warn("A {} refusal had nobody to be sent to: {}", exception.code, exception.message)

            return
        }

        pushes.publish(destination, StompExceptionDto(exception.code.name, exception.message))
    }

    /** The signed-in user behind the command's session, or null. */
    private fun senderIdOf(headers: SimpMessageHeaderAccessor): Long? =
        ((headers.user as? UsernamePasswordAuthenticationToken)?.principal as? UserPrincipal)?.id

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
