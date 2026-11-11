package com.playchess2earn.chess.lobby

import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

class LobbyStaleScheduleTest {
    private val lobbyService = mock(LobbyService::class.java)
    private val clock = Clock.fixed(Instant.parse("2026-11-11T12:00:00Z"), ZoneOffset.UTC)

    private fun schedule(enabled: Boolean) =
        LobbyStaleSchedule(lobbyService, LobbyStaleProperties(enabled = enabled, expireAfter = Duration.ofHours(24)), clock)

    @Test
    fun `the sweep asks for boards older than the configured wait`() {
        schedule(enabled = true).expireStaleBoards()

        verify(lobbyService).expireStaleGames(Instant.parse("2026-11-10T12:00:00Z"))
    }

    @Test
    fun `switched off, it touches nothing`() {
        schedule(enabled = false).expireStaleBoards()

        verifyNoInteractions(lobbyService)
    }
}
