package com.playchess2earn.chess.chat

import com.playchess2earn.chess.chat.dto.StompChatMessageDto
import com.playchess2earn.chess.shared.event.DirectConversationReadEvent
import com.playchess2earn.chess.shared.event.DirectMessageSentEvent
import com.playchess2earn.chess.shared.event.StompSendToUserEvent
import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.privacy.DirectMessageGuard
import com.playchess2earn.chess.shared.privacy.DirectMessagePort
import com.playchess2earn.chess.shared.privacy.DirectMessageRefusal
import com.playchess2earn.chess.shared.web.StompErrorCode
import com.playchess2earn.chess.user.AccountLockProvider
import com.playchess2earn.chess.user.ChatMuteProvider
import com.playchess2earn.chess.user.ChatMuteSnapshot
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserMapper
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.UserService
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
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
import org.springframework.security.core.Authentication
import java.util.Date
import java.util.Optional
import java.util.UUID

/**
 * Who may message whom, and what one send actually does.
 *
 * The gate is checked on EVERY send rather than only when a thread opens —
 * otherwise `messagePolicy` becomes a one-time door that anybody who slipped
 * through keeps forever.
 */
class DirectMessageServiceTest {
    private val conversationRepository = mock(DirectConversationRepository::class.java)
    private val chatRepository = mock(ChatRepository::class.java)
    private val chatMapper = mock(ChatMapper::class.java)
    private val userMapper = mock(UserMapper::class.java)
    private val userService = mock(UserService::class.java)
    private val userRepository = mock(UserRepository::class.java)
    private val accountLockProvider = mock(AccountLockProvider::class.java)
    private val chatMuteProvider = mock(ChatMuteProvider::class.java)
    private val rateLimiter = mock(ChatRateLimiter::class.java)
    private val eventPublisher = mock(ApplicationEventPublisher::class.java)
    private val directMessagePort = mock(DirectMessagePort::class.java)
    private val authentication = mock(Authentication::class.java)

    private val limits = ChatLimitsProperties()

    private val sender = User(id = 7L, email = "s@example.com", nickname = "sender", roles = listOf(UserRole.USER))
    private val recipient = User(id = 9L, email = "r@example.com", nickname = "recip", roles = listOf(UserRole.USER))

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    // The real guard, not a mock: its documented order — a muted person is told
    // they are muted, not that they are posting too fast — is what several of
    // these tests are about.
    private val service =
        DirectMessageService(
            conversationRepository,
            chatRepository,
            chatMapper,
            userMapper,
            userService,
            userRepository,
            accountLockProvider,
            DirectMessageGuard(directMessagePort),
            ChatPostingGuard(rateLimiter, limits, chatMuteProvider),
            limits,
            eventPublisher,
        )

    private fun conversation() =
        DirectConversation(
            id = 3L,
            lowUserId = 7L,
            highUserId = 9L,
            roomKey = DirectConversation.roomKeyFor(7L, 9L),
        )

    private fun stub(unreadForRecipient: Long = 0L) {
        given(userService.getAuthenticatedUser(authentication)).willReturn(sender)
        given(userRepository.findById(9L)).willReturn(Optional.of(recipient))
        given(userRepository.findById(7L)).willReturn(Optional.of(sender))
        given(conversationRepository.findById(3L)).willReturn(Optional.of(conversation()))
        given(conversationRepository.save(nn(any(DirectConversation::class.java))))
            .willAnswer { it.getArgument(0) }
        given(rateLimiter.check(anyLong(), anyString())).willReturn(ChatRateVerdict.ALLOWED)
        given(chatRepository.countByLobbyGameIdAndHiddenFalseAndFromUserId(anyString(), anyLong()))
            .willReturn(unreadForRecipient)
        given(chatRepository.saveAndFlush(nn(any(ChatMessage::class.java)))).willAnswer { invocation ->
            val message = invocation.getArgument<ChatMessage>(0)

            message.apply { createdAt = Date() }
        }
        given(chatMapper.mapToStompDto(nn(any(ChatMessage::class.java)))).willAnswer {
            mock(StompChatMessageDto::class.java)
        }
    }

    private fun refuse(message: String = "This player only accepts messages from friends") {
        given(directMessagePort.messageRefusal(anyLong(), anyLong()))
            .willReturn(DirectMessageRefusal(ApiErrorCode.DM_NOT_ALLOWED, message))
    }

    @Test
    fun `a policy that admits the sender lets the message through`() {
        stub()

        service.sendDirectMessage(authentication, 3L, "hello")

        verify(chatRepository).saveAndFlush(nn(any(ChatMessage::class.java)))
    }

    @Test
    fun `a policy that does not admit the sender refuses on the private error topic`() {
        stub()
        refuse()

        assertThatThrownBy { service.sendDirectMessage(authentication, 3L, "hello") }
            .isInstanceOfSatisfying(ChatException::class.java) {
                // The composer's existing refusal banner listens there, so a new
                // reason costs no new plumbing.
                assertThat(it.code).isEqualTo(StompErrorCode.CHAT_DM_NOT_ALLOWED)
                assertThat(it.destination).isEqualTo(DirectMessageService.topicFor(7L, 3L))
                // Private, not the room: a refusal is between the sender and
                // the server, and `userId` is what routes it there.
                assertThat(it.userId).isEqualTo(7L)
            }

        verify(chatRepository, never()).saveAndFlush(nn(any(ChatMessage::class.java)))
    }

    // Not only at open: policies change and people unfriend each other, and the
    // stricter reading would make the setting a door that never closes again.
    @Test
    fun `unfriending after the thread exists stops the next message`() {
        stub()

        service.sendDirectMessage(authentication, 3L, "before")

        refuse()

        assertThatThrownBy { service.sendDirectMessage(authentication, 3L, "after") }
            .isInstanceOf(ChatException::class.java)
    }

    @Test
    fun `a mute is checked before the rate limit, and says so`() {
        stub()
        given(chatMuteProvider.muteFor(anyLong())).willReturn(
            ChatMuteSnapshot(reason = "Chat abuse", caseId = 5L, mutedAt = Date(0), mutedUntil = null),
        )

        assertThatThrownBy { service.sendDirectMessage(authentication, 3L, "hello") }
            .isInstanceOfSatisfying(ChatException::class.java) {
                assertThat(it.code).isEqualTo(StompErrorCode.CHAT_MUTED)
            }

        // The rate limiter was never even asked — a muted person is told they
        // are muted, not that they are posting too fast.
        verify(rateLimiter, never()).check(anyLong(), anyString())
    }

    @Test
    fun `flood control counts a direct message like any other room`() {
        stub()
        given(rateLimiter.check(anyLong(), anyString())).willReturn(ChatRateVerdict.TOO_FAST)

        assertThatThrownBy { service.sendDirectMessage(authentication, 3L, "hello") }
            .isInstanceOfSatisfying(ChatException::class.java) {
                assertThat(it.code).isEqualTo(StompErrorCode.CHAT_RATE_LIMITED)
            }
    }

    @Test
    fun `one send delivers to both sides`() {
        stub()

        service.sendDirectMessage(authentication, 3L, "hello")

        val events = ArgumentCaptor.forClass(Any::class.java)

        verify(eventPublisher, org.mockito.Mockito.atLeast(2)).publishEvent(nn(events.capture()))

        val delivered = events.allValues.filterIsInstance<StompSendToUserEvent>()

        // The sender's other tabs are as entitled to the line as the recipient
        // is; a thread that only updates on the receiving end looks broken to
        // whoever typed it.
        assertThat(delivered.map { it.user }).containsExactlyInAnyOrder("7", "9")
        assertThat(delivered.map { it.destination }.distinct()).containsExactly("/conversation/3")
    }

    @Test
    fun `the first unread message announces itself, and the rest of the burst does not`() {
        // The counts are what the repository would answer BEFORE each send:
        // nothing outstanding, then one line already waiting. Reading them
        // after the insert would count the message being sent and make the
        // answer "already unread" every time — which is exactly the bug this
        // pins.
        stub(unreadForRecipient = 0L)

        service.sendDirectMessage(authentication, 3L, "first")

        stub(unreadForRecipient = 1L)

        service.sendDirectMessage(authentication, 3L, "second")

        val events = ArgumentCaptor.forClass(Any::class.java)

        verify(eventPublisher, org.mockito.Mockito.atLeastOnce()).publishEvent(nn(events.capture()))

        val sent = events.allValues.filterIsInstance<DirectMessageSentEvent>()

        assertThat(sent).hasSize(2)
        assertThat(sent.map { it.isFirstUnread }).containsExactly(true, false)
    }

    // The invariant behind the debounce, stated directly: if the count is read
    // after the insert it counts the message being sent, and "did this thread
    // just go from read to unread" is answered "no" forever.
    @Test
    fun `the unread count is read before the message is written`() {
        stub()

        service.sendDirectMessage(authentication, 3L, "hello")

        val order = org.mockito.Mockito.inOrder(chatRepository)

        order.verify(chatRepository).countByLobbyGameIdAndHiddenFalseAndFromUserId(anyString(), anyLong())
        order.verify(chatRepository).saveAndFlush(nn(any(ChatMessage::class.java)))
    }

    @Test
    fun `the inbox is bounded, however many threads an account has`() {
        given(userService.getAuthenticatedUser(authentication)).willReturn(sender)
        given(conversationRepository.findAllForUser(anyLong(), nn(any()))).willReturn(emptyList())

        service.inbox(authentication)

        val page = ArgumentCaptor.forClass(org.springframework.data.domain.Pageable::class.java)

        verify(conversationRepository).findAllForUser(anyLong(), nn(page.capture()))
        assertThat(page.value.pageSize).isEqualTo(DirectMessageService.INBOX_SIZE)
    }

    @Test
    fun `reading a thread says so, so the notification can go with it`() {
        stub()

        service.markRead(authentication, 3L)

        val events = ArgumentCaptor.forClass(Any::class.java)

        verify(eventPublisher, org.mockito.Mockito.atLeastOnce()).publishEvent(nn(events.capture()))

        assertThat(events.allValues.filterIsInstance<DirectConversationReadEvent>())
            .singleElement()
            .satisfies({ assertThat(it.readerUserId).isEqualTo(7L) })
    }

    @Test
    fun `somebody else's thread is not readable`() {
        given(userService.getAuthenticatedUser(authentication)).willReturn(
            User(id = 42L, email = "x@example.com", nickname = "x", roles = listOf(UserRole.USER)),
        )
        given(conversationRepository.findById(3L)).willReturn(Optional.of(conversation()))

        assertThatThrownBy { service.history(authentication, 3L, null) }
            .hasMessageContaining("not yours")
    }

    @Test
    fun `a locked account posts nowhere, including here`() {
        stub()
        given(accountLockProvider.lockFor(7L)).willReturn(
            com.playchess2earn.chess.user.AccountLockSnapshot(
                reason = "Cheating",
                lockedAt = Date(0),
                lockedUntil = null,
                caseId = 1L,
            ),
        )

        assertThatThrownBy { service.sendDirectMessage(authentication, 3L, "hello") }
            .hasMessageContaining("locked")
    }

    @Test
    fun `opening a thread is insert-if-absent, and reads back whoever won`() {
        given(userService.getAuthenticatedUser(authentication)).willReturn(sender)
        given(userRepository.findById(9L)).willReturn(Optional.of(recipient))
        given(conversationRepository.insertIfAbsent(anyLong(), anyLong(), anyString())).willReturn(0)
        given(conversationRepository.findByLowUserIdAndHighUserId(7L, 9L)).willReturn(conversation())

        val dto = service.openConversation(authentication, 9L)

        assertThat(dto.id).isEqualTo(3L)
        // Never a plain save: a losing insert would mark the transaction
        // rollback-only and take the recovery read down with it.
        verify(conversationRepository, never()).saveAndFlush(nn(any(DirectConversation::class.java)))
        verify(conversationRepository).insertIfAbsent(7L, 9L, "dm:7:9")
    }

    @Test
    fun `a quoted message from another room is ignored rather than carried across`() {
        stub()

        val foreign =
            ChatMessage(
                id = UUID.randomUUID(),
                type = ChatMessageType.IN_GAME,
                content = "elsewhere",
                lobbyGameId = "game-1",
            )

        given(chatRepository.findById(nn(any(UUID::class.java)))).willReturn(Optional.of(foreign))

        service.sendDirectMessage(authentication, 3L, "hello", foreign.id.toString())

        val saved = ArgumentCaptor.forClass(ChatMessage::class.java)

        verify(chatRepository).saveAndFlush(nn(saved.capture()))
        assertThat(saved.value.replyTo).isNull()
    }

    @Test
    fun `a reply to a hidden message is refused, and neither side hears it`() {
        // EG-497: it went out to both sides quoting the line the Tribunal hid.
        stub()

        val original =
            ChatMessage(
                id = UUID.randomUUID(),
                type = ChatMessageType.PRIVATE,
                content = "the line the Tribunal judged",
                lobbyGameId = DirectConversation.roomKeyFor(7L, 9L),
                hidden = true,
                hiddenByCaseId = 4242L,
            )

        given(chatRepository.findById(original.id!!)).willReturn(Optional.of(original))

        assertThatThrownBy { service.sendDirectMessage(authentication, 3L, "agreed", original.id.toString()) }
            .isInstanceOfSatisfying(ChatException::class.java) {
                assertThat(it.code.name).isEqualTo("CHAT_REPLY_UNAVAILABLE")
                assertThat(it.destination).isEqualTo(DirectMessageService.topicFor(7L, 3L))
                assertThat(it.userId).isEqualTo(7L)
            }

        verify(chatRepository, never()).saveAndFlush(nn(any(ChatMessage::class.java)))
        // Nor the inbox row, whose preview would show the refused reply.
        verify(conversationRepository, never()).save(nn(any(DirectConversation::class.java)))
        verifyNoInteractions(eventPublisher)
    }
}
