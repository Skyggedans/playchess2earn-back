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
    private val awayCreators = mock(LobbyAwayCreatorSweep::class.java)
    private val clock = Clock.fixed(Instant.parse("2026-11-11T12:00:00Z"), ZoneOffset.UTC)

    private fun schedule(
        enabled: Boolean = true,
        creatorAwayEnabled: Boolean = true,
    ) = LobbyStaleSchedule(
        lobbyService,
        awayCreators,
        LobbyStaleProperties(
            enabled = enabled,
            expireAfter = Duration.ofHours(24),
            creatorAwayEnabled = creatorAwayEnabled,
            creatorAwayAfter = Duration.ofSeconds(60),
        ),
        clock,
    )

    @Test
    fun `the sweep asks for boards older than the configured wait`() {
        schedule().expireStaleBoards()

        verify(lobbyService).expireStaleGames(Instant.parse("2026-11-10T12:00:00Z"))
    }

    @Test
    fun `switched off, it touches nothing`() {
        schedule(enabled = false).expireStaleBoards()

        verifyNoInteractions(lobbyService)
    }

    @Test
    fun `the away sweep asks for boards whose creator has been gone longer than the configured grace`() {
        schedule().expireAwayCreatorBoards()

        verify(awayCreators).expireAwayCreatorGames(Instant.parse("2026-11-11T12:00:00Z"), Duration.ofSeconds(60))
    }

    @Test
    fun `the away sweep switched off, or the master switch off, touches nothing`() {
        schedule(creatorAwayEnabled = false).expireAwayCreatorBoards()
        schedule(enabled = false).expireAwayCreatorBoards()

        verifyNoInteractions(awayCreators)
    }
}
