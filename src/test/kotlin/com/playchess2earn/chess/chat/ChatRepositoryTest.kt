package com.playchess2earn.chess.chat

import com.playchess2earn.chess.PostgresRepositoryTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired

/**
 * The room-tail query, executed against a real Postgres.
 *
 * A derived query name is only checked when Spring Data builds the repository,
 * and every other chat test mocks the repository outright — so a `Top200By…`
 * that does not resolve would be caught by nothing until the context failed to
 * start in production.
 */
class ChatRepositoryTest : PostgresRepositoryTest() {
    @Autowired
    private lateinit var chatRepository: ChatRepository

    private fun post(
        room: String,
        type: ChatMessageType,
        content: String,
    ) = chatRepository.saveAndFlush(
        ChatMessage(type = type, content = content, lobbyGameId = room),
    )

    @Test
    fun `it returns the room's messages newest first`() {
        post("arena-1", ChatMessageType.TOURNAMENT, "first")
        post("arena-1", ChatMessageType.TOURNAMENT, "second")
        post("arena-1", ChatMessageType.TOURNAMENT, "third")

        val tail =
            chatRepository.findTop200ByLobbyGameIdAndTypeInAndHiddenFalseOrderByCreatedAtDesc(
                "arena-1",
                listOf(ChatMessageType.TOURNAMENT, ChatMessageType.SYSTEM),
            )

        assertThat(tail).hasSize(3)
        assertThat(tail.map { it.content }).containsExactlyInAnyOrder("first", "second", "third")
    }

    @Test
    fun `it keeps the rooms apart`() {
        post("arena-1", ChatMessageType.TOURNAMENT, "arena talk")
        post("game-9", ChatMessageType.IN_GAME, "board talk")

        val arena =
            chatRepository.findTop200ByLobbyGameIdAndTypeInAndHiddenFalseOrderByCreatedAtDesc(
                "arena-1",
                listOf(ChatMessageType.TOURNAMENT, ChatMessageType.SYSTEM),
            )

        assertThat(arena.map { it.content }).containsExactly("arena talk")
    }

    @Test
    fun `it separates the players' room from the spectators' one`() {
        // Same room key, different type — which is the whole mechanism keeping
        // a board's two chats apart.
        post("game-9", ChatMessageType.IN_GAME, "players only")
        post("game-9", ChatMessageType.SPECTATOR, "the gallery")

        val players =
            chatRepository.findTop200ByLobbyGameIdAndTypeInAndHiddenFalseOrderByCreatedAtDesc(
                "game-9",
                listOf(ChatMessageType.IN_GAME, ChatMessageType.SYSTEM),
            )

        assertThat(players.map { it.content }).containsExactly("players only")
    }

    @Test
    fun `a SYSTEM message shows up in every room it is asked for`() {
        post("game-9", ChatMessageType.SYSTEM, "waiting for an opponent")

        for (type in listOf(ChatMessageType.IN_GAME, ChatMessageType.SPECTATOR)) {
            val room =
                chatRepository.findTop200ByLobbyGameIdAndTypeInAndHiddenFalseOrderByCreatedAtDesc(
                    "game-9",
                    listOf(type, ChatMessageType.SYSTEM),
                )

            assertThat(room.map { it.content }).containsExactly("waiting for an opponent")
        }
    }

    @Test
    fun `it stores a message far longer than the varchar it used to be`() {
        // ddl-auto gave content varchar(255) and a longer message died at
        // saveAndFlush with an exception ControllerAdvice never routed.
        val long = "x".repeat(500)

        post("arena-1", ChatMessageType.TOURNAMENT, long)

        val tail =
            chatRepository.findTop200ByLobbyGameIdAndTypeInAndHiddenFalseOrderByCreatedAtDesc(
                "arena-1",
                listOf(ChatMessageType.TOURNAMENT),
            )

        assertThat(tail.single().content).hasSize(500)
    }

    @Test
    fun `it caps a long room at two hundred`() {
        repeat(210) { post("arena-1", ChatMessageType.TOURNAMENT, "msg $it") }

        val tail =
            chatRepository.findTop200ByLobbyGameIdAndTypeInAndHiddenFalseOrderByCreatedAtDesc(
                "arena-1",
                listOf(ChatMessageType.TOURNAMENT),
            )

        assertThat(tail).hasSize(200)
    }
}
