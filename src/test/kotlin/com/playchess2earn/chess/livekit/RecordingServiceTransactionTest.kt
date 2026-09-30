package com.playchess2earn.chess.livekit

import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.game.GameRoundRepository
import com.playchess2earn.chess.shared.storage.S3Properties
import livekit.LivekitEgress
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionSynchronizationManager
import software.amazon.awssdk.services.s3.presigner.S3Presigner

/**
 * Stamping the move offsets on a recording start runs in the caller's
 * transaction, as one targeted update of the round's moves. Without a
 * transaction it is refused out loud rather than half done.
 *
 * The offsets used to be written through the managed moves, by dirty checking.
 * The game snapshot a move transaction merges back cascades to every move, and
 * wrote its older, empty offsets over them (EG-457); the columns are not
 * updatable through the entity any more.
 */
class RecordingServiceTransactionTest {
    private val repo = mock(GameRecordingRepository::class.java)
    private val gameRepository = mock(GameRepository::class.java)

    private val service =
        RecordingService(
            liveKitService = mock(LiveKitService::class.java),
            repo = repo,
            gameRepository = gameRepository,
            roundRepository = mock(GameRoundRepository::class.java),
            s3Props = S3Properties(bucket = "recordings"),
            s3Presigner = mock(S3Presigner::class.java),
            transactionManager = mock(PlatformTransactionManager::class.java),
        )

    @Test
    fun `a recording start outside a transaction is refused rather than silently unstamped`() {
        val recording = GameRecording(id = "r1", gameId = "g1", roundNumber = 1, status = RecordingStatus.STARTING)
        val started = LivekitEgress.EgressInfo.newBuilder().setEgressId("e1").setStartedAt(1_000_000_000L).build()

        given(repo.findByEgressId("e1")).willReturn(recording)

        assertThatThrownBy { service.markStarted(started) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("transaction")
    }

    @Test
    fun `a recording start stamps the round's earlier moves in one targeted update`() {
        val recording = GameRecording(id = "r1", gameId = "g1", roundNumber = 2, status = RecordingStatus.STARTING)
        // Nanoseconds: one second past the epoch.
        val started =
            LivekitEgress.EgressInfo
                .newBuilder()
                .setEgressId("e1")
                .setStartedAt(1_000_000_000L)
                .build()

        given(repo.findByEgressId("e1")).willReturn(recording)
        TransactionSynchronizationManager.setActualTransactionActive(true)

        try {
            service.markStarted(started)
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false)
        }

        verify(gameRepository).backfillVideoOffsets("g1", 2, 1_000L)
        verify(gameRepository, never()).findById(anyString())
    }
}
