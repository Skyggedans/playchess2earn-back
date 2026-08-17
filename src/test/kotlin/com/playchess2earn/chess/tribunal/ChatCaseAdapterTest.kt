package com.playchess2earn.chess.tribunal

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock

/**
 * The adapter behind `chat`'s [com.playchess2earn.chess.chat.ChatCasePort].
 *
 * It lives here, in the provider, so `chat` never learns the Tribunal exists —
 * the same inversion as [TribunalAdapter] and [CollusionCaseAdapter].
 */
class ChatCaseAdapterTest {
    private val tribunalService = mock(TribunalService::class.java)
    private val adapter = ChatCaseAdapter(tribunalService)

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private fun openedCase() =
        TribunalCase(
            id = 42L,
            gameId = null,
            type = TribunalCaseType.CHAT_ABUSE,
            accusedNickname = "rude",
            status = CaseStatus.OPEN,
        )

    @Test
    fun `it hands back the id of the case it opened`() {
        given(tribunalService.openChatAbuseCase(nn(anyString()), nn(anyString()), nn(anyString())))
            .willReturn(openedCase())

        assertThat(adapter.openChatAbuseCase("rude", "reporter", "you play like a rock")).isEqualTo(42L)
    }

    @Test
    fun `an already-open case yields no id rather than an error`() {
        // A room that turns on one person produces one review, not forty, and
        // the caller still records the report.
        given(tribunalService.openChatAbuseCase(nn(anyString()), nn(anyString()), nn(anyString())))
            .willReturn(null)

        assertThat(adapter.openChatAbuseCase("rude", "reporter", "again")).isNull()
    }

    @Test
    fun `a chat case carries no game, which is why it is not a complaint`() {
        // ComplaintService requires both parties to have played the same board.
        // A spectator reporting an arena message shares no game with the author,
        // so that invariant is false here and the case is opened game-less.
        assertThat(openedCase().gameId).isNull()
        assertThat(openedCase().type).isEqualTo(TribunalCaseType.CHAT_ABUSE)
    }
}
