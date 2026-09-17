package com.playchess2earn.chess.livekit

import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.game.GameRoundRepository
import com.playchess2earn.chess.shared.storage.S3Properties
import livekit.LivekitEgress
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.springframework.transaction.PlatformTransactionManager
import software.amazon.awssdk.services.s3.presigner.S3Presigner

/**
 * Stamping the move offsets on a recording start relies on the caller's
 * transaction: the moves are managed rows, and dirty checking writes them at
 * commit. Without a transaction they would be silently lost, so the service
 * refuses loudly instead -- the explicit save that used to be there (a no-op
 * merge of a managed game, dropped by the write-boundary rule) was the only
 * thing that made a missing transaction fail out loud.
 */
class RecordingServiceTransactionTest {
    private val repo = mock(GameRecordingRepository::class.java)

    private val service =
        RecordingService(
            liveKitService = mock(LiveKitService::class.java),
            repo = repo,
            gameRepository = mock(GameRepository::class.java),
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
}
