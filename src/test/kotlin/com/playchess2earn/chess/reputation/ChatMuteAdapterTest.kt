package com.playchess2earn.chess.reputation

import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import java.util.Date

/**
 * The port that keeps `chat` and `user` from depending on `reputation`.
 *
 * The adapter lives here, in the module that already depends on `user`, so the
 * edge points the right way and no Spring Modulith cycle forms — the same shape
 * as [AccountLockAdapter].
 */
class ChatMuteAdapterTest {
    private val chatMuteService = mock(ChatMuteService::class.java)
    private val adapter = ChatMuteAdapter(chatMuteService)

    private val user = User(id = 7L, email = "a@example.com", nickname = "a", roles = listOf(UserRole.USER))

    @Test
    fun `it hands over the standing mute as a snapshot`() {
        val mutedAt = Date(1_700_000_000_000)
        val mutedUntil = Date(1_700_604_800_000)

        given(chatMuteService.activeMute(anyLong()))
            .willReturn(ChatMute(user = user, reason = "Chat abuse", caseId = 3L, mutedAt = mutedAt, mutedUntil = mutedUntil))

        val snapshot = adapter.muteFor(7L)

        assertThat(snapshot).isNotNull
        assertThat(snapshot!!.reason).isEqualTo("Chat abuse")
        assertThat(snapshot.caseId).isEqualTo(3L)
        assertThat(snapshot.mutedAt).isEqualTo(mutedAt)
        assertThat(snapshot.mutedUntil).isEqualTo(mutedUntil)
    }

    @Test
    fun `a permanent mute keeps its null term across the boundary`() {
        // Null means permanent on both sides; mapping it to anything else would
        // turn a permanent sanction into one that silently expires.
        given(chatMuteService.activeMute(anyLong()))
            .willReturn(ChatMute(user = user, reason = "r", mutedAt = Date(0), mutedUntil = null))

        assertThat(adapter.muteFor(7L)!!.mutedUntil).isNull()
    }

    @Test
    fun `nobody muted means no snapshot`() {
        given(chatMuteService.activeMute(anyLong())).willReturn(null)

        assertThat(adapter.muteFor(7L)).isNull()
    }
}
