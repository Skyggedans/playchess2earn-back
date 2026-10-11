package com.playchess2earn.chess.game

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.playchess2earn.chess.shared.security.UserPrincipal
import com.playchess2earn.chess.shared.web.ControllerAdvice
import com.playchess2earn.chess.shared.web.StompErrorCode
import com.playchess2earn.chess.shared.web.StompExceptionDto
import com.playchess2earn.chess.shared.web.pushesOver
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.UserService
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.slf4j.LoggerFactory
import org.springframework.messaging.Message
import org.springframework.messaging.handler.annotation.support.AnnotationExceptionHandlerMethodResolver
import org.springframework.messaging.simp.SimpMessageHeaderAccessor
import org.springframework.messaging.simp.SimpMessagingTemplate
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.content
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.test.web.servlet.setup.MockMvcBuilders

/**
 * A game that does not exist, asked for over REST (EG-527).
 *
 * `GET /game/{id}` used to answer 500, and Tomcat logged the `GameException`
 * at ERROR with its whole stack: a refused STOMP command carries no HTTP
 * status, and nothing on the REST side gave it one. Crawlers and stale links
 * hit it, and so does every client polling the game in the few hundred
 * milliseconds between a lobby accept and the listener that writes the row --
 * the deploy canary and the e2e scripts, by design.
 */
class GameNotFoundOverRestTest {
    private val gameService = mock(GameService::class.java)
    private val socket = mock(SimpMessagingTemplate::class.java)
    private val advice = ControllerAdvice(pushesOver(socket))

    private val mvc: MockMvc =
        MockMvcBuilders
            .standaloneSetup(
                GameController(
                    gameService,
                    mock(GameHistoryService::class.java),
                    mock(HeadToHeadService::class.java),
                    mock(UserService::class.java),
                ),
            ).setControllerAdvice(advice)
            .build()

    private val appender = ListAppender<ILoggingEvent>()
    private val root = LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME) as Logger
    private val adviceLogger = LoggerFactory.getLogger(ControllerAdvice::class.java) as Logger
    private val adviceLevel = adviceLogger.level

    @BeforeEach
    fun setUp() {
        adviceLogger.level = Level.DEBUG
        appender.start()
        root.addAppender(appender)

        val notFound = GameException(StompErrorCode.GAME_NOT_FOUND, "Game not found", MISSING)

        given(gameService.getGame(MISSING)).willThrow(notFound)
        given(gameService.getRounds(MISSING)).willThrow(notFound)
        given(gameService.getRound(anyString(), anyInt())).willThrow(notFound)
    }

    @AfterEach
    fun tearDown() {
        root.detachAppender(appender)
        adviceLogger.level = adviceLevel
    }

    @ParameterizedTest
    @ValueSource(strings = ["/game/$MISSING", "/game/$MISSING/rounds", "/game/$MISSING/rounds/1"])
    fun `a game that does not exist is a 404 in the usual error body`(path: String) {
        mvc
            .perform(get(path))
            .andExpect(status().isNotFound)
            .andExpect(content().contentTypeCompatibleWith("application/json"))
            .andExpect(jsonPath("$.code").value(404))
            .andExpect(jsonPath("$.message").value("Game not found"))
    }

    @Test
    fun `a game that does not exist is logged at DEBUG, never as an error`() {
        mvc.perform(get("/game/$MISSING")).andExpect(status().isNotFound)

        assertThat(appender.list.filter { it.level.isGreaterOrEqual(Level.WARN) }).isEmpty()
        assertThat(appender.list.filter { it.loggerName == ControllerAdvice::class.java.name })
            .singleElement()
            .satisfies({ assertThat(it.level).isEqualTo(Level.DEBUG) })
            .satisfies({ assertThat(it.formattedMessage).contains(MISSING) })
    }

    @Test
    fun `any other refused game command reaching REST still fails as it did`() {
        // Only the missing game is mapped: no other STOMP code has an HTTP
        // meaning decided for it yet.
        given(gameService.getGame("g-1")).willThrow(GameException(StompErrorCode.GAME_STATE_STALE, "stale", "g-1"))

        assertThatThrownBy { mvc.perform(get("/game/g-1")) }
            .rootCause()
            .isInstanceOf(GameException::class.java)
            .hasMessage("stale")
    }

    @Test
    fun `over STOMP a missing game is still the sender's refusal on their own error topic`() {
        val handler = AnnotationExceptionHandlerMethodResolver(ControllerAdvice::class.java)
        val notFound = GameException(StompErrorCode.GAME_NOT_FOUND, "Game not found", MISSING)

        assertThat(handler.resolveMethod(notFound)?.name).isEqualTo("handleMessageException")

        advice.handleMessageException(notFound, sentBy(), mock(Message::class.java))

        verify(socket).convertAndSend("/topic/user/5/game/errors", StompExceptionDto("GAME_NOT_FOUND", "Game not found"))
    }

    private fun sentBy(): SimpMessageHeaderAccessor =
        SimpMessageHeaderAccessor.create().apply {
            val principal = UserPrincipal(User(id = 5L, email = "u5@example.com", nickname = "u5", roles = listOf(UserRole.USER)))

            user = UsernamePasswordAuthenticationToken(principal, "", principal.authorities)
        }

    private companion object {
        const val MISSING = "NoSuchGm"
    }
}
