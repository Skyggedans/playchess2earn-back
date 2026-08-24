package com.playchess2earn.chess.chat

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.data.domain.PageRequest
import java.util.Date

/**
 * The inbox queries and the pair constraint, against a real Postgres.
 *
 * Derived query names resolve only when Spring Data builds the repository, and
 * these are long enough — `countByLobbyGameIdAndHiddenFalseAndFromUserIdAndCreatedAtAfter`
 * — that a typo would be invisible until the context failed to start in
 * production. That is the reason `ChatRepositoryTest` exists at all.
 */
class DirectConversationRepositoryTest : PostgresRepositoryTest() {
    @Autowired
    private lateinit var conversationRepository: DirectConversationRepository

    @Autowired
    private lateinit var chatRepository: ChatRepository

    @Autowired
    private lateinit var userRepository: UserRepository

    private fun user(nickname: String) =
        userRepository.saveAndFlush(
            User(email = "$nickname@example.com", nickname = nickname, roles = listOf(UserRole.USER)),
        )

    private fun conversation(a: Long, b: Long) =
        conversationRepository.saveAndFlush(
            DirectConversation(
                lowUserId = minOf(a, b),
                highUserId = maxOf(a, b),
                roomKey = DirectConversation.roomKeyFor(a, b),
            ),
        )

    @Test
    fun `one pair can only ever hold one conversation`() {
        val alice = user("alice").id!!
        val bob = user("bob").id!!

        conversation(alice, bob)

        // The unique index is the only level at which two people opening the
        // same thread at once cannot both succeed.
        assertThatThrownBy { conversation(bob, alice) }.isInstanceOf(Exception::class.java)
    }

    @Test
    fun `the inbox finds a conversation from either side`() {
        val alice = user("alice").id!!
        val bob = user("bob").id!!

        conversation(alice, bob)

        val page = PageRequest.of(0, 50)

        assertThat(conversationRepository.findAllForUser(alice, page)).hasSize(1)
        assertThat(conversationRepository.findAllForUser(bob, page)).hasSize(1)
        assertThat(conversationRepository.findAllForUser(alice + bob + 100, page)).isEmpty()
    }

    @Test
    fun `unread counts only the other side's messages, and only the new ones`() {
        val alice = user("alice")
        val bob = user("bob")
        val room = DirectConversation.roomKeyFor(alice.id!!, bob.id!!)

        chatRepository.saveAndFlush(
            ChatMessage(type = ChatMessageType.PRIVATE, content = "old", lobbyGameId = room, fromUser = bob),
        )

        // `created_at` is written by Hibernate at millisecond resolution, so
        // without a gap the "old" message and the cutoff share a timestamp and
        // the strictly-after predicate has nothing to separate.
        Thread.sleep(5)

        val cutoff = Date()

        Thread.sleep(5)

        chatRepository.saveAndFlush(
            ChatMessage(type = ChatMessageType.PRIVATE, content = "new", lobbyGameId = room, fromUser = bob),
        )
        chatRepository.saveAndFlush(
            ChatMessage(type = ChatMessageType.PRIVATE, content = "mine", lobbyGameId = room, fromUser = alice),
        )

        assertThat(
            chatRepository.countByLobbyGameIdAndHiddenFalseAndFromUserId(room, bob.id!!),
        ).isEqualTo(2)

        assertThat(
            chatRepository.countByLobbyGameIdAndHiddenFalseAndFromUserIdAndCreatedAtAfter(
                room,
                bob.id!!,
                cutoff,
            ),
        ).isEqualTo(1)
    }

    @Test
    fun `a hidden message stops counting the moment a verdict hides it`() {
        val alice = user("alice")
        val bob = user("bob")
        val room = DirectConversation.roomKeyFor(alice.id!!, bob.id!!)

        chatRepository.saveAndFlush(
            ChatMessage(
                type = ChatMessageType.PRIVATE,
                content = "hidden by a case",
                lobbyGameId = room,
                fromUser = bob,
                hidden = true,
            ),
        )

        assertThat(
            chatRepository.countByLobbyGameIdAndHiddenFalseAndFromUserId(room, bob.id!!),
        ).isZero()
    }

    @Test
    fun `a thread page comes back newest first, older than the cursor`() {
        val alice = user("alice")
        val bob = user("bob")
        val room = DirectConversation.roomKeyFor(alice.id!!, bob.id!!)

        chatRepository.saveAndFlush(
            ChatMessage(type = ChatMessageType.PRIVATE, content = "first", lobbyGameId = room, fromUser = bob),
        )

        Thread.sleep(5)

        val cursor = Date()

        Thread.sleep(5)

        chatRepository.saveAndFlush(
            ChatMessage(type = ChatMessageType.PRIVATE, content = "second", lobbyGameId = room, fromUser = bob),
        )

        val page =
            chatRepository.findTop50ByLobbyGameIdAndHiddenFalseAndCreatedAtBeforeOrderByCreatedAtDesc(room, cursor)

        assertThat(page.map { it.content }).containsExactly("first")
    }

    // The bug this pins: a first page built as `Date(Long.MAX_VALUE)` is year
    // 292278994, which Postgres rejects outright — so every thread's first read
    // 500'd, and no in-memory test could see it.
    @Test
    fun `the newest page needs no cursor at all`() {
        val alice = user("alice")
        val bob = user("bob")
        val room = DirectConversation.roomKeyFor(alice.id!!, bob.id!!)

        chatRepository.saveAndFlush(
            ChatMessage(type = ChatMessageType.PRIVATE, content = "hello", lobbyGameId = room, fromUser = bob),
        )

        val page = chatRepository.findTop50ByLobbyGameIdAndHiddenFalseOrderByCreatedAtDesc(room)

        assertThat(page.map { it.content }).containsExactly("hello")
    }

    @Test
    fun `the room key is the same whichever side asks for it`() {
        assertThat(DirectConversation.roomKeyFor(9, 4)).isEqualTo(DirectConversation.roomKeyFor(4, 9))
        assertThat(DirectConversation.roomKeyFor(4, 9)).isEqualTo("dm:4:9")
    }
}
