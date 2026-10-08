package com.playchess2earn.chess.shared.web

import com.playchess2earn.chess.GameRule
import com.playchess2earn.chess.chat.ChatException
import com.playchess2earn.chess.game.GameException
import com.playchess2earn.chess.shared.security.UserPrincipal
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.messaging.Message
import org.springframework.messaging.simp.SimpMessageHeaderAccessor
import org.springframework.messaging.simp.SimpMessagingTemplate
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken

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
    private val advice = ControllerAdvice(pushesOver(socket))

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    /** The headers of a command sent by user [id] over an authenticated session, or by nobody known. */
    private fun sentBy(id: Long?): SimpMessageHeaderAccessor =
        SimpMessageHeaderAccessor.create().apply {
            if (id != null) {
                val principal =
                    UserPrincipal(User(id = id, email = "u$id@example.com", nickname = "u$id", roles = listOf(UserRole.USER)))

                user = UsernamePasswordAuthenticationToken(principal, "", principal.authorities)
            }
        }

    private fun publish(
        exception: StompException,
        senderId: Long? = null,
    ): String {
        advice.handleMessageException(
            exception,
            sentBy(senderId),
            mock(Message::class.java),
        )

        val destination = ArgumentCaptor.forClass(String::class.java)

        verify(socket).convertAndSend(nn(destination.capture()), nn(any(StompExceptionDto::class.java)))

        return destination.value
    }

    @Test
    @GameRule("GR-INTER-02")
    fun `a refused game command reaches only the player who sent it`() {
        // It went to the game's error topic, which the opponent and every
        // spectator read: one player's refused move or offer was the whole
        // room's business (EG-430).
        val destination = publish(GameException(StompErrorCode.MOVE_NOT_VALID, "no", "g-1"), senderId = 5L)

        assertThat(destination).isEqualTo("/topic/user/5/game/errors")
        assertThat(destination).doesNotContain("errors/errors")
    }

    @Test
    fun `a game refusal nobody can be told about is published nowhere`() {
        advice.handleMessageException(
            GameException(StompErrorCode.GAME_NOT_FOUND, "gone", "g-1"),
            sentBy(null),
            mock(Message::class.java),
        )

        verify(socket, never()).convertAndSend(anyString(), nn(any(StompExceptionDto::class.java)))
    }

    @Test
    fun `a refusal naming its player goes to that player, whoever the session is`() {
        val destination =
            publish(GameException(StompErrorCode.STAKE_REFUSED, "no", "g-1", userId = 7L), senderId = 5L)

        assertThat(destination).isEqualTo("/topic/user/7/game/errors")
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
