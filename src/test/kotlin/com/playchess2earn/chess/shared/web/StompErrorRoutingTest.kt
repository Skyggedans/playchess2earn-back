package com.playchess2earn.chess.shared.web

import com.playchess2earn.chess.GameRule
import com.playchess2earn.chess.chat.ChatException
import com.playchess2earn.chess.game.GameException
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.springframework.messaging.Message
import org.springframework.messaging.simp.SimpMessageHeaderAccessor
import org.springframework.messaging.simp.SimpMessagingTemplate

/**
 * Where a refused STOMP command is published.
 *
 * This pins a contract with the client, which subscribes to
 * `<destination>/errors` for every destination it reads. The suffix used to be
 * appended by both the exception and `ControllerAdvice`, so every error landed
 * at `…/errors/errors` — one segment deeper than anybody listens — and no STOMP
 * error had ever reached a client.
 */
class StompErrorRoutingTest {
    private val socket = mock(SimpMessagingTemplate::class.java)
    private val advice = ControllerAdvice(socket)

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private fun publish(exception: StompException): String {
        advice.handleMessageException(
            exception,
            SimpMessageHeaderAccessor.create(),
            mock(Message::class.java),
        )

        val destination = ArgumentCaptor.forClass(String::class.java)

        verify(socket).convertAndSend(nn(destination.capture()), nn(any(StompExceptionDto::class.java)))

        return destination.value
    }

    @Test
    @GameRule("GR-INTER-02")
    fun `a game error lands on the topic the client subscribes to`() {
        val destination = publish(GameException(StompErrorCode.MOVE_NOT_VALID, "no", "g-1"))

        assertThat(destination).isEqualTo("/topic/game/g-1/errors")
        assertThat(destination).doesNotContain("errors/errors")
    }

    @Test
    @GameRule("GR-INTER-16")
    fun `a game refusal about one player reaches that player alone`() {
        // A stake refused for one player's balance or play limits is their
        // business: on the game's error topic it would reach the opponent and
        // every spectator.
        val destination =
            publish(GameException(StompErrorCode.UNABLE_TO_CONFIRM_OFFER, "no", "g-1", userId = 7L))

        assertThat(destination).isEqualTo("/topic/user/7/game/errors")
        assertThat(destination).doesNotContain("g-1")
    }

    @Test
    fun `a chat error with no user goes to the room's error topic`() {
        val destination =
            publish(
                ChatException(
                    StompErrorCode.USER_NOT_IN_GAME,
                    "no",
                    "/topic/game/g-1/chat",
                ),
            )

        assertThat(destination).isEqualTo("/topic/game/g-1/chat/errors")
    }

    @Test
    fun `a chat error naming a user is delivered to that user alone`() {
        // The arena case: publishing this to the room would show one person's
        // rejection to the whole field.
        val destination =
            publish(
                ChatException(
                    StompErrorCode.CHAT_RATE_LIMITED,
                    "slow down",
                    "/topic/tournament/arena-1/chat",
                    userId = 7L,
                ),
            )

        assertThat(destination).isEqualTo("/topic/user/7/chat/errors")
        assertThat(destination).doesNotContain("tournament")
    }

    @Test
    fun `the payload carries the code the client renders its copy from`() {
        advice.handleMessageException(
            ChatException(StompErrorCode.CHAT_MUTED, "muted", "/topic/tournament/a/chat", 7L),
            SimpMessageHeaderAccessor.create(),
            mock(Message::class.java),
        )

        val payload = ArgumentCaptor.forClass(StompExceptionDto::class.java)

        verify(socket).convertAndSend(nn(any(String::class.java)), nn(payload.capture()))

        assertThat(payload.value.code).isEqualTo("CHAT_MUTED")
    }
}
