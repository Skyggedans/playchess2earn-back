package com.playchess2earn.chess.chat

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.chat.dto.ChatQuoteDto
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.shared.privacy.DirectMessageGuard
import com.playchess2earn.chess.shared.privacy.DirectMessagePort
import com.playchess2earn.chess.user.AccountLockProvider
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserMapperImpl
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.UserService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.orm.jpa.TestEntityManager
import org.springframework.context.ApplicationEventPublisher
import org.springframework.security.core.Authentication

/**
 * A hidden message's quotes, read back the way the history endpoints read
 * them, against a real Postgres (EG-497).
 *
 * The history queries drop the hidden row itself, but a reply to it is not
 * hidden, and its quote is built from the eagerly loaded `replyTo` — so the
 * arena's endpoint, which needs no authentication, served the convicted text as
 * the reply's `q.text`. Real repositories, the moderation service the Tribunal
 * calls to hide, and the generated mapper; the persistence context is flushed
 * and cleared after the writes, so every read comes from the database as a
 * separate request's would.
 */
class ChatHistoryQuoteTest : PostgresRepositoryTest() {
    @Autowired
    private lateinit var chatRepository: ChatRepository

    @Autowired
    private lateinit var chatReportRepository: ChatReportRepository

    @Autowired
    private lateinit var conversationRepository: DirectConversationRepository

    @Autowired
    private lateinit var userRepository: UserRepository

    @Autowired
    private lateinit var entityManager: TestEntityManager

    private val chatMapper = ChatMapperImpl(UserMapperImpl())
    private val userService = mock(UserService::class.java)
    private val authentication = mock(Authentication::class.java)

    private fun chatService() =
        ChatService(
            chatRepository,
            chatMapper,
            mock(GameRepository::class.java),
            userService,
            mock(ApplicationEventPublisher::class.java),
            ChatLimitsProperties(),
            mock(ChatPostingGuard::class.java),
        )

    private fun directMessageService() =
        DirectMessageService(
            conversationRepository,
            chatRepository,
            chatMapper,
            UserMapperImpl(),
            userService,
            userRepository,
            mock(AccountLockProvider::class.java),
            DirectMessageGuard(mock(DirectMessagePort::class.java)),
            mock(ChatPostingGuard::class.java),
            ChatLimitsProperties(),
            mock(ApplicationEventPublisher::class.java),
        )

    private fun moderation() = ChatModerationService(chatRepository, chatReportRepository)

    private fun user(nickname: String) =
        userRepository.saveAndFlush(
            User(email = "$nickname@example.com", nickname = nickname, roles = listOf(UserRole.USER)),
        )

    private fun post(
        room: String,
        type: ChatMessageType,
        from: User,
        content: String,
        replyTo: ChatMessage? = null,
    ) = chatRepository.saveAndFlush(
        ChatMessage(type = type, content = content, lobbyGameId = room, fromUser = from, replyTo = replyTo),
    )

    /** Everything written so far is in the database, and nothing is remembered. */
    private fun fresh() {
        entityManager.flush()
        entityManager.clear()
    }

    /**
     * A GUILTY CHAT_ABUSE verdict on [message], hidden by the service the
     * Tribunal calls, in a later session than the post, as a verdict always is.
     *
     * Read back in a session of its own too: hiding is an update statement, and
     * a message this session still held would keep the `hidden = false` it was
     * loaded with.
     */
    private fun convict(
        message: ChatMessage,
        caseId: Long,
    ) {
        chatReportRepository.saveAndFlush(
            ChatReport(
                messageId = message.id!!,
                roomKey = message.lobbyGameId,
                reporterNickname = "reporter",
                accusedNickname = message.fromUser!!.nickname,
                caseId = caseId,
            ),
        )

        fresh()

        assertThat(moderation().hideReportedMessages(caseId)).isEqualTo(1)

        fresh()
    }

    @Test
    fun `the arena's history serves a reply to a hidden line without its quote`() {
        val white = user("white")
        val black = user("black")
        val abuse = post("arena-1", ChatMessageType.TOURNAMENT, white, "the line the Tribunal judged")
        val reply = post("arena-1", ChatMessageType.TOURNAMENT, black, "a reply to it", replyTo = abuse)

        convict(abuse, caseId = 4242L)

        val history = chatService().getTournamentHistory("arena-1")

        // The hidden row itself is gone (EG-214), and so is everything it said.
        assertThat(history.map { it.id }).containsExactly(reply.id)
        assertThat(history.single().quote).isNull()
    }

    @Test
    fun `an appeal brings the line and its quotes back`() {
        val white = user("white")
        val black = user("black")
        val abuse = post("arena-1", ChatMessageType.TOURNAMENT, white, "the line the Tribunal judged")
        val reply = post("arena-1", ChatMessageType.TOURNAMENT, black, "a reply to it", replyTo = abuse)

        convict(abuse, caseId = 4242L)

        assertThat(moderation().unhideMessages(4242L)).isEqualTo(1)

        fresh()

        val history = chatService().getTournamentHistory("arena-1")

        assertThat(history.map { it.id }).containsExactlyInAnyOrder(abuse.id, reply.id)
        assertThat(history.single { it.id == reply.id }.quote)
            .isEqualTo(ChatQuoteDto(who = "white", text = "the line the Tribunal judged"))
    }

    @Test
    fun `a reply to a line nobody hid keeps its quote`() {
        val white = user("white")
        val black = user("black")
        val fine = post("arena-1", ChatMessageType.TOURNAMENT, white, "good luck")
        val reply = post("arena-1", ChatMessageType.TOURNAMENT, black, "and to you", replyTo = fine)

        fresh()

        val history = chatService().getTournamentHistory("arena-1")

        assertThat(history.single { it.id == reply.id }.quote)
            .isEqualTo(ChatQuoteDto(who = "white", text = "good luck"))
    }

    @Test
    fun `a direct thread's page serves a reply to a hidden line without its quote`() {
        val white = user("white")
        val black = user("black")
        val low = minOf(white.id!!, black.id!!)
        val high = maxOf(white.id!!, black.id!!)
        val conversation =
            conversationRepository.saveAndFlush(
                DirectConversation(lowUserId = low, highUserId = high, roomKey = DirectConversation.roomKeyFor(low, high)),
            )
        val abuse = post(conversation.roomKey, ChatMessageType.PRIVATE, white, "the line the Tribunal judged")
        val reply = post(conversation.roomKey, ChatMessageType.PRIVATE, black, "a reply to it", replyTo = abuse)

        convict(abuse, caseId = 4242L)

        given(userService.getAuthenticatedUser(authentication)).willReturn(black)

        val page = directMessageService().history(authentication, conversation.id!!, before = null)

        assertThat(page.map { it.id }).containsExactly(reply.id)
        assertThat(page.single().quote).isNull()
    }
}
