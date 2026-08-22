package com.playchess2earn.chess.chat

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import java.util.UUID

/**
 * Taking a convicted message out of circulation.
 *
 * A GUILTY CHAT_ABUSE verdict used to silence the author and leave the message
 * up, permanently and publicly readable — so a successful report changed
 * nothing about the abuse itself.
 */
class ChatModerationServiceTest {
    private val chatRepository = mock(ChatRepository::class.java)
    private val chatReportRepository = mock(ChatReportRepository::class.java)
    private val service = ChatModerationService(chatRepository, chatReportRepository)

    private val messageId = UUID.randomUUID()

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private fun message(hidden: Boolean = false) =
        ChatMessage(
            id = messageId,
            type = ChatMessageType.TOURNAMENT,
            content = "you play like a rock",
            lobbyGameId = "arena-1",
            hidden = hidden,
        )

    private fun report() =
        ChatReport(
            messageId = messageId,
            roomKey = "arena-1",
            reporterNickname = "reporter",
            accusedNickname = "rude",
            caseId = 104L,
        )

    @BeforeEach
    fun setUp() {
        given(chatRepository.saveAndFlush(nn(any(ChatMessage::class.java)))).willAnswer { it.getArgument(0) }
        given(chatRepository.save(nn(any(ChatMessage::class.java)))).willAnswer { it.getArgument(0) }
    }

    @Test
    fun `it hides the message the case was opened over`() {
        given(chatReportRepository.findAllByCaseId(anyLong())).willReturn(listOf(report()))
        given(chatRepository.findAllById(nn(any()))).willReturn(listOf(message()))

        assertThat(service.hideReportedMessages(104L)).isEqualTo(1)

        val saved = ArgumentCaptor.forClass(ChatMessage::class.java)

        verify(chatRepository).save(nn(saved.capture()))

        assertThat(saved.value.hidden).isTrue()
        assertThat(saved.value.hiddenByCaseId).isEqualTo(104L)
    }

    @Test
    fun `the row is kept, not deleted`() {
        // It is the evidence the panel judged, and a case is appealable.
        given(chatReportRepository.findAllByCaseId(anyLong())).willReturn(listOf(report()))
        given(chatRepository.findAllById(nn(any()))).willReturn(listOf(message()))

        service.hideReportedMessages(104L)

        verify(chatRepository, never()).delete(nn(any(ChatMessage::class.java)))
        verify(chatRepository, never()).deleteById(nn(any(UUID::class.java)))
    }

    @Test
    fun `hiding preserves the message's identity and text`() {
        // Saving a copy without the id would insert a second row and leave the
        // original visible — the failure this entity's non-data-class shape invites.
        given(chatReportRepository.findAllByCaseId(anyLong())).willReturn(listOf(report()))
        given(chatRepository.findAllById(nn(any()))).willReturn(listOf(message()))

        service.hideReportedMessages(104L)

        val saved = ArgumentCaptor.forClass(ChatMessage::class.java)

        verify(chatRepository).save(nn(saved.capture()))

        assertThat(saved.value.id).isEqualTo(messageId)
        assertThat(saved.value.content).isEqualTo("you play like a rock")
        assertThat(saved.value.lobbyGameId).isEqualTo("arena-1")
        assertThat(saved.value.type).isEqualTo(ChatMessageType.TOURNAMENT)
    }

    @Test
    fun `an already-hidden message is not written again`() {
        given(chatReportRepository.findAllByCaseId(anyLong())).willReturn(listOf(report()))
        given(chatRepository.findAllById(nn(any()))).willReturn(listOf(message(hidden = true)))

        assertThat(service.hideReportedMessages(104L)).isZero()

        verify(chatRepository, never()).save(nn(any(ChatMessage::class.java)))
    }

    @Test
    fun `a case with no reported messages hides nothing`() {
        // An auto-detected or complaint-born CHAT_ABUSE case has no chat_reports
        // rows behind it, and must not be an error.
        given(chatReportRepository.findAllByCaseId(anyLong())).willReturn(emptyList())

        assertThat(service.hideReportedMessages(104L)).isZero()
    }

    @Test
    fun `a failure costs the tidying, never the verdict`() {
        // It runs inside resolve()'s transaction: throwing here would roll back
        // the verdict, the reputation penalty and the mute along with it.
        given(chatReportRepository.findAllByCaseId(anyLong())).willThrow(RuntimeException("boom"))

        assertThat(service.hideReportedMessages(104L)).isZero()
    }

    // --------------------------------------------------------------- unhide

    @Test
    fun `an overturned case puts its messages back`() {
        given(chatRepository.findAllByHiddenByCaseId(104L)).willReturn(listOf(message(hidden = true)))

        assertThat(service.unhideMessages(104L)).isEqualTo(1)

        val captor = ArgumentCaptor.forClass(ChatMessage::class.java)

        verify(chatRepository).save(nn(captor.capture()))
        assertThat(captor.value.hidden).isFalse()
        assertThat(captor.value.hiddenByCaseId).isNull()
        // The JPA trap again: a dropped id would insert a visible duplicate
        // alongside the hidden original.
        assertThat(captor.value.id).isEqualTo(messageId)
    }

    /**
     * A player can have lines taken down by more than one case. Overturning one
     * verdict is not a licence to undo another, and the query is keyed by case
     * precisely so it cannot be.
     */
    @Test
    fun `unhide restores only the messages this case hid`() {
        given(chatRepository.findAllByHiddenByCaseId(104L)).willReturn(emptyList())

        assertThat(service.unhideMessages(104L)).isZero()

        verify(chatRepository, never()).save(nn(any(ChatMessage::class.java)))
    }

    @Test
    fun `unhide never throws`() {
        given(chatRepository.findAllByHiddenByCaseId(anyLong())).willThrow(RuntimeException("db is down"))

        // It runs inside the appeal's transaction; a message left hidden is untidy,
        // losing the overturn over it is not acceptable.
        assertThat(service.unhideMessages(104L)).isZero()
    }
}
