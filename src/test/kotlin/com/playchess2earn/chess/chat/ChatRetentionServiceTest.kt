package com.playchess2earn.chess.chat

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import java.time.Duration
import java.util.Date

/**
 * Bounding how long chat is kept.
 *
 * Chat is free-text user content, served without authentication, and was
 * retained indefinitely because nothing in the product erases anything. A
 * window does not answer a deletion *request* — that still needs an
 * account-erasure path — but it stops "forever" being the default.
 */
class ChatRetentionServiceTest {
    private val chatRepository = mock(ChatRepository::class.java)

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private fun service(retention: Duration?) = ChatRetentionService(chatRepository, ChatLimitsProperties(retention = retention))

    private fun message(text: String) = ChatMessage(type = ChatMessageType.TOURNAMENT, content = text, lobbyGameId = "arena-1")

    @Test
    fun `with no window configured it does nothing at all`() {
        // The default. Enabling retention has to be somebody's decision with a
        // number attached, not a silent data loss on the next deploy.
        assertThat(service(null).sweep()).isZero()

        verify(chatRepository, never()).findTop500ByCreatedAtBefore(nn(any(Date::class.java)))
    }

    @Test
    fun `it deletes what is past the window`() {
        given(chatRepository.findTop500ByCreatedAtBefore(nn(any(Date::class.java))))
            .willReturn(listOf(message("old"), message("older")))
            .willReturn(emptyList())

        assertThat(service(Duration.ofDays(30)).sweep()).isEqualTo(2)

        verify(chatRepository).deleteAll(nn(any()))
    }

    @Test
    fun `a full batch is followed by another pass`() {
        // The first sweep on a long-lived database can face an enormous backlog,
        // and one statement holding locks over all of it is worse than several.
        val full = List(500) { message("msg $it") }

        given(chatRepository.findTop500ByCreatedAtBefore(nn(any(Date::class.java))))
            .willReturn(full)
            .willReturn(listOf(message("tail")))
            .willReturn(emptyList())

        assertThat(service(Duration.ofDays(30)).sweep()).isEqualTo(501)
    }

    @Test
    fun `nothing to sweep is not an error`() {
        given(chatRepository.findTop500ByCreatedAtBefore(nn(any(Date::class.java))))
            .willReturn(emptyList())

        assertThat(service(Duration.ofDays(30)).sweep()).isZero()

        verify(chatRepository, never()).deleteAll(nn(any()))
    }

    @Test
    fun `the cutoff is the window behind now, not ahead of it`() {
        // A sign error here would delete everything.
        given(chatRepository.findTop500ByCreatedAtBefore(nn(any(Date::class.java))))
            .willReturn(emptyList())

        val before = Date()

        service(Duration.ofDays(30)).sweep()

        val cutoff = org.mockito.ArgumentCaptor.forClass(Date::class.java)

        verify(chatRepository).findTop500ByCreatedAtBefore(nn(cutoff.capture()))

        assertThat(cutoff.value).isBefore(before)
        assertThat(cutoff.value).isCloseTo(Date(before.time - 30L * 86_400_000), 5000)
    }
}
