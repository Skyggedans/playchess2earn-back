package com.playchess2earn.chess.chat

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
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
 *
 * What the two updates do to the row is proved against Postgres in
 * [ChatModerationRepositoryTest]; these pin what the service asks for.
 */
class ChatModerationServiceTest {
    private val chatRepository = mock(ChatRepository::class.java)
    private val chatReportRepository = mock(ChatReportRepository::class.java)
    private val service = ChatModerationService(chatRepository, chatReportRepository)

    private val messageId = UUID.randomUUID()

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private fun report() =
        ChatReport(
            messageId = messageId,
            roomKey = "arena-1",
            reporterNickname = "reporter",
            accusedNickname = "rude",
            caseId = 104L,
        )

    @Test
    fun `it hides the message the case was opened over`() {
        given(chatReportRepository.findAllByCaseId(anyLong())).willReturn(listOf(report()))
        given(chatRepository.hide(listOf(messageId), 104L)).willReturn(1)

        assertThat(service.hideReportedMessages(104L)).isEqualTo(1)

        verify(chatRepository).hide(listOf(messageId), 104L)
    }

    @Test
    fun `the row is kept, not deleted`() {
        // It is the evidence the panel judged, and a case is appealable.
        given(chatReportRepository.findAllByCaseId(anyLong())).willReturn(listOf(report()))

        service.hideReportedMessages(104L)

        verify(chatRepository, never()).delete(nn(any(ChatMessage::class.java)))
        verify(chatRepository, never()).deleteById(nn(any(UUID::class.java)))
    }

    @Test
    fun `hiding never saves a rebuilt row`() {
        // The rebuilt row lost the inherited timestamps, so a hide wrote
        // `created_at = NULL` (EG-499).
        given(chatReportRepository.findAllByCaseId(anyLong())).willReturn(listOf(report()))

        service.hideReportedMessages(104L)

        verify(chatRepository, never()).save(nn(any(ChatMessage::class.java)))
    }

    @Test
    fun `a case with no reported messages hides nothing`() {
        // An auto-detected or complaint-born CHAT_ABUSE case has no chat_reports
        // rows behind it, and must not be an error.
        given(chatReportRepository.findAllByCaseId(anyLong())).willReturn(emptyList())

        assertThat(service.hideReportedMessages(104L)).isZero()

        verify(chatRepository, never()).hide(nn(any()), anyLong())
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
        given(chatRepository.unhide(104L)).willReturn(1)

        assertThat(service.unhideMessages(104L)).isEqualTo(1)

        verify(chatRepository).unhide(104L)
        verify(chatRepository, never()).save(nn(any(ChatMessage::class.java)))
    }

    @Test
    fun `unhide never throws`() {
        given(chatRepository.unhide(anyLong())).willThrow(RuntimeException("db is down"))

        // It runs inside the appeal's transaction; a message left hidden is untidy,
        // losing the overturn over it is not acceptable.
        assertThat(service.unhideMessages(104L)).isZero()
    }
}
