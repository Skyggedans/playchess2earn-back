package com.playchess2earn.chess.chat

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.playchess2earn.chess.chat.dto.ChatQuoteDto
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserMapperImpl
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.util.Date
import java.util.UUID

/**
 * The quote a reply carries, through the generated mapper itself.
 *
 * A message hidden by a GUILTY CHAT_ABUSE verdict drops out of every history
 * query, but a reply to it is not hidden, and the reply's quote is built from
 * its `replyTo` — so the convicted text rode along as `q.text` on every
 * history read and every broadcast (EG-497). The real `ChatMapperImpl` rather
 * than a mock, because the defect lived in what MapStruct generated.
 */
class ChatMapperTest {
    private val mapper = ChatMapperImpl(UserMapperImpl())

    private val author = User(id = 3L, email = "a@example.com", nickname = "author", roles = listOf(UserRole.USER))

    private fun original(hidden: Boolean) =
        ChatMessage(
            id = UUID.randomUUID(),
            type = ChatMessageType.TOURNAMENT,
            content = "the line the Tribunal judged",
            lobbyGameId = "arena-1",
            fromUser = author,
            hidden = hidden,
            hiddenByCaseId = if (hidden) 4242L else null,
        ).apply { createdAt = Date(0) }

    private fun reply(to: ChatMessage) =
        ChatMessage(
            id = UUID.randomUUID(),
            type = ChatMessageType.TOURNAMENT,
            content = "a reply to it",
            lobbyGameId = "arena-1",
            replyTo = to,
        ).apply { createdAt = Date(1) }

    @Test
    fun `a reply to a hidden message quotes nothing from it`() {
        val dto = mapper.mapToStompDto(reply(to = original(hidden = true)))

        assertThat(dto.quote).isNull()
        // The reply itself is not what was convicted, and is still served whole.
        assertThat(dto.content).isEqualTo("a reply to it")
    }

    @Test
    fun `a reply to a visible message quotes its author and text`() {
        val dto = mapper.mapToStompDto(reply(to = original(hidden = false)))

        assertThat(dto.quote).isEqualTo(ChatQuoteDto(who = "author", text = "the line the Tribunal judged"))
    }

    @Test
    fun `the hidden text is nowhere in what goes over the wire`() {
        // What a client is actually sent. No `q` at all rather than an empty
        // one: a placeholder would announce the removal to a room that EG-214
        // deliberately tells nothing.
        val json = jacksonObjectMapper().writeValueAsString(mapper.mapToStompDto(reply(to = original(hidden = true))))

        assertThat(json).doesNotContain("the line the Tribunal judged")
        assertThat(json).doesNotContain("\"q\"")
    }
}
