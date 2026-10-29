package com.playchess2earn.chess.livekit

import com.playchess2earn.chess.game.Game
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.game.GameRoundRepository
import com.playchess2earn.chess.shared.security.UserPrincipal
import com.playchess2earn.chess.shared.storage.S3Properties
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import livekit.LivekitEgress
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.http.HttpStatus
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionSynchronizationManager
import software.amazon.awssdk.services.s3.presigner.S3Presigner
import java.util.Optional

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
            recordingAccess = RecordingAccess(mock(RecordingReviewPort::class.java)),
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

    /**
     * The access check runs before the recording row is read (EG-639). A 403
     * for a round with a video and a 404 for one without would tell a stranger
     * which games were recorded; both endpoints refuse first instead.
     */
    @Test
    fun `a refused viewer is not told whether a recording exists`() {
        val stranger = UserPrincipal(User(id = 7, email = "stranger@pc2e.local", nickname = "stranger", roles = listOf(UserRole.USER)))
        val game = mock(Game::class.java)

        given(game.currentRoundNumber).willReturn(2)
        given(gameRepository.findById("g1")).willReturn(Optional.of(game))

        assertThatThrownBy { service.getRecordingForRound("g1", 2, stranger) }
            .isInstanceOfSatisfying(LiveKitException::class.java) {
                assertThat(it.statusCode).isEqualTo(HttpStatus.FORBIDDEN)
            }
        assertThatThrownBy { service.getRecordingForGame("g1", stranger) }
            .isInstanceOfSatisfying(LiveKitException::class.java) {
                assertThat(it.statusCode).isEqualTo(HttpStatus.FORBIDDEN)
            }

        verify(repo, never()).findByGameIdAndRoundNumber(anyString(), anyInt())
    }
}
