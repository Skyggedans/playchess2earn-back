package com.playchess2earn.chess.chat

import com.playchess2earn.chess.chat.dto.StompChatMessageDto
import com.playchess2earn.chess.game.Game
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.shared.event.LobbyGameCreatedEvent
import com.playchess2earn.chess.shared.event.StompSendEvent
import com.playchess2earn.chess.shared.web.ControllerAdvice
import com.playchess2earn.chess.shared.web.StompErrorCode
import com.playchess2earn.chess.shared.web.StompExceptionDto
import com.playchess2earn.chess.shared.web.pushesOver
import com.playchess2earn.chess.user.ChatMuteProvider
import com.playchess2earn.chess.user.ChatMuteSnapshot
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.UserService
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.assertj.core.api.Assertions.catchThrowableOfType
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.context.ApplicationEventPublisher
import org.springframework.messaging.Message
import org.springframework.messaging.simp.SimpMessageHeaderAccessor
import org.springframework.messaging.simp.SimpMessagingTemplate
import org.springframework.security.core.Authentication
import java.util.Date
import java.util.Optional
import java.util.UUID

/**
 * What a message has to survive, and where a refusal is delivered.
 *
 * The arena room is the reason both matter. Its history endpoint is public and
 * its audience is the whole field, so an unbounded room is a free full-table
 * scan and a rejection published to the room is one person's problem shown to
 * five hundred people.
 */
class ChatServiceTest {
    private val chatRepository = mock(ChatRepository::class.java)
    private val chatMapper = mock(ChatMapper::class.java)
    private val gameRepository = mock(GameRepository::class.java)
    private val userService = mock(UserService::class.java)
    private val eventPublisher = mock(ApplicationEventPublisher::class.java)
    private val rateLimiter = mock(ChatRateLimiter::class.java)
    private val authentication = mock(Authentication::class.java)

    private val sender = User(id = 7L, email = "s@example.com", nickname = "sender", roles = listOf(UserRole.USER))

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private val chatMuteProvider = mock(ChatMuteProvider::class.java)

    // The guard is the real one: its ORDER (mute before rate limit) is what
    // several tests below are actually about, and a mock would test nothing.
    private fun service(props: ChatLimitsProperties = ChatLimitsProperties()) =
        ChatService(
            chatRepository,
            chatMapper,
            gameRepository,
            userService,
            eventPublisher,
            props,
            ChatPostingGuard(rateLimiter, props, chatMuteProvider),
        )

    private fun muted(until: Date? = Date(System.currentTimeMillis() + 86_400_000L)) {
        given(chatMuteProvider.muteFor(anyLong()))
            .willReturn(ChatMuteSnapshot(reason = "Chat abuse", caseId = 5L, mutedAt = Date(0), mutedUntil = until))
    }

    @BeforeEach
    fun setUp() {
        given(userService.getAuthenticatedUser(nn(any(Authentication::class.java)))).willReturn(sender)
        given(rateLimiter.check(anyLong(), nn(anyString()))).willReturn(ChatRateVerdict.ALLOWED)
        given(chatRepository.saveAndFlush(nn(any(ChatMessage::class.java)))).willAnswer { it.getArgument(0) }
        given(chatMapper.mapToStompDto(nn(any(ChatMessage::class.java)))).willReturn(mock(StompChatMessageDto::class.java))
    }

    private fun sendTournament(
        text: String,
        props: ChatLimitsProperties = ChatLimitsProperties(),
    ) = service(props).sendTournamentMessage(authentication, "arena-1", text)

    private fun refusal(
        text: String,
        props: ChatLimitsProperties = ChatLimitsProperties(),
    ) = catchThrowableOfType(ChatException::class.java) { sendTournament(text, props) }

    @Test
    fun `an arena message is stored in the room and broadcast to its topic`() {
        sendTournament("nice game")

        val message = ArgumentCaptor.forClass(ChatMessage::class.java)

        verify(chatRepository).saveAndFlush(nn(message.capture()))

        assertThat(message.value.type).isEqualTo(ChatMessageType.TOURNAMENT)
        assertThat(message.value.lobbyGameId).isEqualTo("arena-1")
        assertThat(message.value.content).isEqualTo("nice game")
        // A tournament message has no Game row; the room key carries it.
        assertThat(message.value.game).isNull()

        val event = ArgumentCaptor.forClass(StompSendEvent::class.java)

        verify(eventPublisher).publishEvent(nn(event.capture()))

        assertThat(event.value.destination).isEqualTo("/topic/tournament/arena-1/chat")
    }

    @Test
    fun `the stored text is the normalized one`() {
        sendTournament("  nice game  ")

        val message = ArgumentCaptor.forClass(ChatMessage::class.java)

        verify(chatRepository).saveAndFlush(nn(message.capture()))

        assertThat(message.value.content).isEqualTo("nice game")
    }

    @Test
    fun `a blank message is refused and never reaches the room`() {
        val error = refusal("   \n  ")

        assertThat(error.code).isEqualTo(StompErrorCode.CHAT_MESSAGE_EMPTY)

        verify(chatRepository, never()).saveAndFlush(nn(any(ChatMessage::class.java)))
        verify(eventPublisher, never()).publishEvent(nn(any(StompSendEvent::class.java)))
    }

    @Test
    fun `an over-long message is refused before the rate limiter is charged`() {
        val error = refusal("x".repeat(501))

        assertThat(error.code).isEqualTo(StompErrorCode.CHAT_MESSAGE_TOO_LONG)

        verify(rateLimiter, never()).check(anyLong(), nn(anyString()))
    }

    @Test
    fun `a flooding message is refused`() {
        given(rateLimiter.check(anyLong(), nn(anyString()))).willReturn(ChatRateVerdict.TOO_MANY)

        assertThat(refusal("hello").code).isEqualTo(StompErrorCode.CHAT_RATE_LIMITED)
    }

    @Test
    fun `a refusal is addressed to the sender, not to the room`() {
        // THE test for the arena. errorDestination is what ControllerAdvice
        // publishes to; if it were the room's, five hundred spectators would be
        // told that one of them is posting too fast.
        given(rateLimiter.check(anyLong(), nn(anyString()))).willReturn(ChatRateVerdict.TOO_MANY)

        val error = refusal("hello")

        assertThat(error.userId).isEqualTo(7L)
        assertThat(error.destination).isEqualTo("/topic/tournament/arena-1/chat")
        assertThat(error.errorDestination).isEqualTo("/topic/user/7/chat/errors")
    }

    @Test
    fun `a room no tournament could have is refused before anything is written`() {
        // The room key is the destination's own path segment, so a client can
        // name anything. No tournament id is longer than 16 characters
        // (tournaments.id); a longer key used to reach the insert and fail it on
        // chat_messages.lobby_game_id, telling the sender nothing (EG-500).
        service().sendTournamentMessage(authentication, "A".repeat(16), "hello")

        val error =
            catchThrowableOfType(ChatException::class.java) {
                service().sendTournamentMessage(authentication, "A".repeat(17), "hello")
            }

        assertThat(error.code).isEqualTo(StompErrorCode.CHAT_ROOM_UNKNOWN)
        assertThat(error.errorDestination).isEqualTo("/topic/user/7/chat/errors")

        verify(chatRepository).saveAndFlush(nn(any(ChatMessage::class.java)))
    }

    @Test
    fun `the kill switch keeps the empty check and drops the rest`() {
        // A blank message is malformed input, not a limit, so it survives the
        // switch; the length cap and the rate limiter do not.
        val off = ChatLimitsProperties(enabled = false)

        assertThat(refusal("  ", off).code).isEqualTo(StompErrorCode.CHAT_MESSAGE_EMPTY)

        sendTournament("x".repeat(5_000), off)

        verify(rateLimiter, never()).check(anyLong(), nn(anyString()))
        verify(chatRepository).saveAndFlush(nn(any(ChatMessage::class.java)))
    }

    @Test
    fun `a muted sender is refused, and told so`() {
        muted()

        val error = refusal("hello")

        assertThat(error.code).isEqualTo(StompErrorCode.CHAT_MUTED)

        verify(chatRepository, never()).saveAndFlush(nn(any(ChatMessage::class.java)))
    }

    @Test
    fun `a muted sender is told about the mute, not about the rate limit`() {
        // Honesty, and the reason the mute check precedes the limiter: somebody
        // serving a Tribunal sentence must not be told they are typing too fast.
        muted()
        given(rateLimiter.check(anyLong(), nn(anyString()))).willReturn(ChatRateVerdict.TOO_MANY)

        assertThat(refusal("hello").code).isEqualTo(StompErrorCode.CHAT_MUTED)

        verify(rateLimiter, never()).check(anyLong(), nn(anyString()))
    }

    @Test
    fun `the flood-control kill switch does not lift a Tribunal mute`() {
        // THE test for the switch. It turns off flood control; a mute is a
        // sentence, and an operator silencing the limiter must not silently
        // un-mute everybody the Tribunal has convicted.
        muted()

        assertThat(refusal("hello", ChatLimitsProperties(enabled = false)).code)
            .isEqualTo(StompErrorCode.CHAT_MUTED)
    }

    @Test
    fun `a mute silences the player's own board too, not just the arena`() {
        // A mute confined to the arena is worked around by opening a game.
        muted()

        val game = mock(com.playchess2earn.chess.game.Game::class.java)

        given(game.whitePlayerNickname).willReturn("sender")
        given(gameRepository.findById(nn(anyString()))).willReturn(java.util.Optional.of(game))

        val error =
            catchThrowableOfType(ChatException::class.java) {
                service().sendGameMessage(authentication, "g-1", "hello")
            }

        assertThat(error.code).isEqualTo(StompErrorCode.CHAT_MUTED)
        assertThat(error.errorDestination).isEqualTo("/topic/user/7/chat/errors")
    }

    @Test
    fun `an expired mute does not silence anybody`() {
        // The provider computes expiry, so "no mute" is what arrives here — this
        // pins that the service asks rather than reading a raw row.
        given(chatMuteProvider.muteFor(anyLong())).willReturn(null)

        sendTournament("hello")

        verify(chatRepository).saveAndFlush(nn(any(ChatMessage::class.java)))
    }

    @Test
    fun `history asks for the newest messages and hands them back oldest-first`() {
        val older = ChatMessage(type = ChatMessageType.TOURNAMENT, content = "first", lobbyGameId = "arena-1")
        val newer = ChatMessage(type = ChatMessageType.TOURNAMENT, content = "second", lobbyGameId = "arena-1")

        given(
            chatRepository.findTop200ByLobbyGameIdAndTypeInAndHiddenFalseOrderByCreatedAtDesc(
                nn(anyString()),
                nn(any()),
            ),
        ).willReturn(listOf(newer, older))

        val rendered = mutableListOf<String?>()

        given(chatMapper.mapToStompDto(nn(any(ChatMessage::class.java)))).willAnswer {
            rendered.add(it.getArgument<ChatMessage>(0).content)
            mock(StompChatMessageDto::class.java)
        }

        service().getTournamentHistory("arena-1")

        assertThat(rendered).containsExactly("first", "second")
    }

    @Test
    fun `history includes the room's own type alongside SYSTEM`() {
        given(
            chatRepository.findTop200ByLobbyGameIdAndTypeInAndHiddenFalseOrderByCreatedAtDesc(
                nn(anyString()),
                nn(any()),
            ),
        ).willReturn(emptyList())

        service().getTournamentHistory("arena-1")

        @Suppress("UNCHECKED_CAST")
        val types = ArgumentCaptor.forClass(Collection::class.java) as ArgumentCaptor<Collection<ChatMessageType>>

        verify(chatRepository).findTop200ByLobbyGameIdAndTypeInAndHiddenFalseOrderByCreatedAtDesc(
            nn(anyString()),
            nn(types.capture()),
        )

        assertThat(types.value).containsExactlyInAnyOrder(ChatMessageType.TOURNAMENT, ChatMessageType.SYSTEM)
    }

    /** A line a GUILTY CHAT_ABUSE verdict hid, still loadable by id — as the row is. */
    private fun hiddenLine(
        room: String,
        game: Game? = null,
    ): ChatMessage =
        ChatMessage(
            id = UUID.randomUUID(),
            type = ChatMessageType.TOURNAMENT,
            content = "the line the Tribunal judged",
            game = game,
            lobbyGameId = room,
            hidden = true,
            hiddenByCaseId = 4242L,
        ).also { given(chatRepository.findById(it.id!!)).willReturn(Optional.of(it)) }

    /** A board the sender plays on. */
    private fun board(gameId: String): Game {
        val game = mock(Game::class.java)

        given(game.id).willReturn(gameId)
        given(game.whitePlayerNickname).willReturn("sender")
        given(gameRepository.findById(gameId)).willReturn(Optional.of(game))

        return game
    }

    private fun replyInArena(to: ChatMessage) = service().sendTournamentMessage(authentication, "arena-1", "agreed", to.id.toString())

    @Test
    fun `a reply to a hidden line is refused to its sender, and the arena hears nothing`() {
        // EG-497: it was accepted, and the broadcast carried the hidden text in
        // its quote to everybody in the room — the verdict undone by one reply.
        val original = hiddenLine("arena-1")

        assertThatThrownBy { replyInArena(original) }
            .isInstanceOfSatisfying(ChatException::class.java) {
                // By name: the name is what the client is sent and renders its copy from.
                assertThat(it.code.name).isEqualTo("CHAT_REPLY_UNAVAILABLE")
                assertThat(it.errorDestination).isEqualTo("/topic/user/7/chat/errors")
            }

        verify(chatRepository, never()).saveAndFlush(nn(any(ChatMessage::class.java)))
        verifyNoInteractions(eventPublisher)
    }

    @Test
    fun `a reply to a hidden line on a board is refused in the players' room`() {
        val original = hiddenLine("g-1", board("g-1"))

        assertThatThrownBy { service().sendGameMessage(authentication, "g-1", "agreed", original.id.toString()) }
            .isInstanceOfSatisfying(ChatException::class.java) {
                assertThat(it.code.name).isEqualTo("CHAT_REPLY_UNAVAILABLE")
                assertThat(it.errorDestination).isEqualTo("/topic/user/7/chat/errors")
            }

        verify(chatRepository, never()).saveAndFlush(nn(any(ChatMessage::class.java)))
        verifyNoInteractions(eventPublisher)
    }

    @Test
    fun `a reply to a hidden line on a board is refused in the spectators' room`() {
        val original = hiddenLine("g-1", board("g-1"))

        assertThatThrownBy { service().sendSpectatorMessage(authentication, "g-1", "agreed", original.id.toString()) }
            .isInstanceOfSatisfying(ChatException::class.java) {
                assertThat(it.code.name).isEqualTo("CHAT_REPLY_UNAVAILABLE")
                assertThat(it.errorDestination).isEqualTo("/topic/user/7/chat/errors")
            }

        verify(chatRepository, never()).saveAndFlush(nn(any(ChatMessage::class.java)))
        verifyNoInteractions(eventPublisher)
    }

    @Test
    fun `a refused reply costs nothing against the flood limit`() {
        // The limiter remembers the words for its duplicate window: charged
        // here, the same words sent again without the quote would come back as
        // "posting too fast".
        val original = hiddenLine("arena-1")

        assertThatThrownBy { replyInArena(original) }.isInstanceOf(ChatException::class.java)

        verify(rateLimiter, never()).check(anyLong(), nn(anyString()))
    }

    @Test
    fun `the flood-control kill switch does not reopen a hidden line to replies`() {
        // Hiding is the Tribunal's, like the mute; the switch turns off flood
        // control and nothing else.
        val off = ChatLimitsProperties(enabled = false)
        val original = hiddenLine("arena-1")

        assertThatThrownBy {
            service(off).sendTournamentMessage(authentication, "arena-1", "agreed", original.id.toString())
        }.isInstanceOfSatisfying(ChatException::class.java) {
            assertThat(it.code.name).isEqualTo("CHAT_REPLY_UNAVAILABLE")
        }
    }

    @Test
    fun `a muted sender answering a hidden line is told about the mute`() {
        // The likeliest sender of that reply is the line's own author, whom the
        // same verdict muted — and the sentence is what they are owed an answer
        // about.
        muted()

        val error = catchThrowableOfType(ChatException::class.java) { replyInArena(hiddenLine("arena-1")) }

        assertThat(error.code).isEqualTo(StompErrorCode.CHAT_MUTED)
    }

    @Test
    fun `the refused reply is published to its sender alone, as a code`() {
        // ControllerAdvice turns the exception into the frame; on the room's
        // error topic one member's refused reply would reach the whole arena.
        val socket = mock(SimpMessagingTemplate::class.java)

        val error = catchThrowableOfType(ChatException::class.java) { replyInArena(hiddenLine("arena-1")) }

        assertThat(error).isNotNull()

        ControllerAdvice(pushesOver(socket)).handleMessageException(error, SimpMessageHeaderAccessor.create(), mock(Message::class.java))

        val destination = ArgumentCaptor.forClass(String::class.java)
        val payload = ArgumentCaptor.forClass(StompExceptionDto::class.java)

        verify(socket).convertAndSend(nn(destination.capture()), nn(payload.capture()))

        assertThat(destination.value).isEqualTo("/topic/user/7/chat/errors")
        assertThat(payload.value.code).isEqualTo("CHAT_REPLY_UNAVAILABLE")
    }

    // ---- the greeting a lobby gets when it opens (EG-510) ---------------
    //
    // Its event can come round again, minutes late: resubmitted after the
    // listener failed, or after the replica running it stopped before Modulith
    // marked it complete. One greeting per table, and none once the game is on.

    @Test
    fun `a lobby gets its waiting-for-opponent line once, however often its event comes`() {
        given(
            chatRepository.existsByLobbyGameIdAndTypeAndSystemCode(
                "g1",
                ChatMessageType.SYSTEM,
                ChatSystemCode.WAITING_FOR_OPPONENT.code,
            ),
        ).willReturn(true)

        service().onLobbyGameCreated(LobbyGameCreatedEvent("g1"))

        verify(chatRepository, never()).saveAndFlush(nn(any(ChatMessage::class.java)))
        verifyNoInteractions(eventPublisher)
    }

    @Test
    fun `a lobby whose game has started gets no waiting-for-opponent line`() {
        given(gameRepository.existsById("g1")).willReturn(true)

        service().onLobbyGameCreated(LobbyGameCreatedEvent("g1"))

        verify(chatRepository, never()).saveAndFlush(nn(any(ChatMessage::class.java)))
        verifyNoInteractions(eventPublisher)
    }

    @Test
    fun `a lobby that opens gets its waiting-for-opponent line`() {
        service().onLobbyGameCreated(LobbyGameCreatedEvent("g1"))

        val message = ArgumentCaptor.forClass(ChatMessage::class.java)

        verify(chatRepository).saveAndFlush(nn(message.capture()))
        assertThat(message.value.systemCode).isEqualTo(ChatSystemCode.WAITING_FOR_OPPONENT.code)
    }
}
