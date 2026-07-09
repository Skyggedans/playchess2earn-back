package com.playchess2earn.chess.game

import com.playchess2earn.chess.livekit.LiveKitService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import java.time.Duration
import java.util.Optional

class StaleGameCleanupServiceTest {

    private val gameService = mock(GameService::class.java)
    private val gameRepository = mock(GameRepository::class.java)
    private val liveKitService = mock(LiveKitService::class.java)
    private val props = StaleGameProperties()

    private val service = StaleGameCleanupService(gameService, gameRepository, liveKitService, props)

    private fun gameWith(status: GameStatus): Game =
        mock(Game::class.java).also { given(it.status).willReturn(status) }

    @Test
    fun reconcilesRoomsOfTerminalGamesButLeavesLiveOnesAlone() {
        // Build the game mocks first: gameWith() itself stubs, so nesting it inside
        // a willReturn(...) argument would trip Mockito's UnfinishedStubbingException.
        val dead = gameWith(GameStatus.CANCEL)
        val live = gameWith(GameStatus.PROGRESS)

        given(liveKitService.listActiveRoomNames()).willReturn(listOf("dead", "live", "gone"))
        given(gameRepository.findById("dead")).willReturn(Optional.of(dead))
        given(gameRepository.findById("live")).willReturn(Optional.of(live))
        given(gameRepository.findById("gone")).willReturn(Optional.empty())

        val summary = service.reconcileLiveKitRooms()

        assertThat(summary).isEqualTo(ReconcileSummary(roomsReconciled = 2, roomsFailed = 0))
        verify(liveKitService).stopRecordingForGame("dead")
        verify(liveKitService).deleteGameRoom("dead")
        verify(liveKitService).stopRecordingForGame("gone")
        verify(liveKitService).deleteGameRoom("gone")
        verify(liveKitService, never()).deleteGameRoom("live")
    }

    @Test
    fun cleanupDelegatesToAbandonAndReconcile() {
        given(gameService.abandonStaleGames(Duration.ofHours(24)))
            .willReturn(AbandonSummary(2, 0, 0))
        given(liveKitService.listActiveRoomNames()).willReturn(emptyList())

        val result = service.cleanup()

        assertThat(result.abandon).isEqualTo(AbandonSummary(2, 0, 0))
        assertThat(result.reconcile).isEqualTo(ReconcileSummary(0, 0))
        verify(gameService).abandonStaleGames(Duration.ofHours(24))
    }
}
