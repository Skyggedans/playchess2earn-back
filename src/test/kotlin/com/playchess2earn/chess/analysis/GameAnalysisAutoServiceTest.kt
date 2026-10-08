package com.playchess2earn.chess.analysis

import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.event.GameConcludedEvent
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor
import java.util.Optional

class GameAnalysisAutoServiceTest {
    private val repository = mock(GameAnalysisRepository::class.java)
    private val analysisService = mock(GameAnalysisService::class.java)
    private val executor = mock(ThreadPoolTaskExecutor::class.java)
    private val self = mock(GameAnalysisAutoService::class.java)

    private val properties = AnalysisProperties(enabled = true)
    private val auto = AnalysisAutoProperties()

    private val service =
        GameAnalysisAutoService(
            gameAnalysisRepository = repository,
            gameAnalysisService = analysisService,
            properties = properties,
            auto = auto,
            antiCheat = AntiCheatProperties(),
            analysisExecutor = executor,
            self = self,
        )

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private fun concluded(
        staked: Boolean = true,
        variant: GameVariant = GameVariant.CLASSIC,
        plies: Int = 40,
    ) = GameConcludedEvent(
        gameId = "g1",
        roundNumber = 1,
        variant = variant,
        staked = staked,
        plies = plies,
    )

    private fun existing(
        status: GameAnalysisStatus,
        attempts: Int = 0,
    ): GameAnalysis = GameAnalysis(gameId = "g1", roundNumber = 1, status = status).also { it.attempts = attempts }

    private fun storedRow(analysis: GameAnalysis?) {
        given(repository.findById(nn(any(GameAnalysisId::class.java))))
            .willReturn(Optional.ofNullable(analysis))
    }

    // --- eligibility -------------------------------------------------------

    @Test
    fun `a concluded staked game of a covered variant is analysed`() {
        assertThat(service.isEligible(concluded())).isTrue()
    }

    @Test
    fun `a casual game is not worth engine time`() {
        assertThat(service.isEligible(concluded(staked = false))).isFalse()
    }

    @Test
    fun `a game too short to say anything is skipped`() {
        assertThat(service.isEligible(concluded(plies = auto.minPlies - 1))).isFalse()
    }

    @Test
    fun `a variant the pass does not cover is skipped`() {
        assertThat(service.isEligible(concluded(variant = GameVariant.ATOMIC))).isFalse()
    }

    @Test
    fun `nothing is queued while the engine is switched off`() {
        val offService =
            GameAnalysisAutoService(
                gameAnalysisRepository = repository,
                gameAnalysisService = analysisService,
                properties = AnalysisProperties(enabled = false),
                auto = auto,
                antiCheat = AntiCheatProperties(),
                analysisExecutor = executor,
                self = self,
            )

        offService.onGameConcluded(concluded())

        verify(self, never()).enqueue(anyString(), anyInt())
        verify(executor, never()).execute(nn(any(Runnable::class.java)))
    }

    @Test
    fun `the automation can be switched off without switching off the eval bar`() {
        val offService =
            GameAnalysisAutoService(
                gameAnalysisRepository = repository,
                gameAnalysisService = analysisService,
                properties = properties,
                auto = AnalysisAutoProperties(enabled = false),
                antiCheat = AntiCheatProperties(),
                analysisExecutor = executor,
                self = self,
            )

        offService.onGameConcluded(concluded())

        verify(self, never()).enqueue(anyString(), anyInt())
    }

    // --- claiming ----------------------------------------------------------

    @Test
    fun `a round nobody has claimed is queued as pending and automatic`() {
        storedRow(null)

        assertThat(service.enqueue("g1", 1)).isTrue()

        val saved = ArgumentCaptor.forClass(GameAnalysis::class.java)

        verify(repository).save(nn(saved.capture()))
        assertThat(saved.value.status).isEqualTo(GameAnalysisStatus.PENDING)
        assertThat(saved.value.source).isEqualTo(GameAnalysisSource.AUTOMATIC)
    }

    @Test
    fun `an already analysed round is left alone`() {
        // The conclusion event is re-published on every terminal save, so a
        // rematch series announces its earlier rounds again.
        storedRow(existing(GameAnalysisStatus.READY))

        assertThat(service.enqueue("g1", 1)).isFalse()

        verify(repository, never()).save(nn(any(GameAnalysis::class.java)))
    }

    @Test
    fun `a round already in flight is not queued twice`() {
        storedRow(existing(GameAnalysisStatus.PENDING))

        assertThat(service.enqueue("g1", 1)).isFalse()
    }

    @Test
    fun `a failed round under the attempt ceiling is retried`() {
        storedRow(existing(GameAnalysisStatus.FAILED, attempts = auto.maxAttempts - 1))

        assertThat(service.enqueue("g1", 1)).isTrue()
    }

    @Test
    fun `a round that has burned its attempts is given up on`() {
        storedRow(existing(GameAnalysisStatus.FAILED, attempts = auto.maxAttempts))

        assertThat(service.enqueue("g1", 1)).isFalse()

        verify(repository, never()).save(nn(any(GameAnalysis::class.java)))
    }

    // --- submission --------------------------------------------------------

    @Test
    fun `a claimed round is handed to the analysis pool`() {
        given(self.enqueue("g1", 1)).willReturn(true)

        service.submit("g1", 1)

        verify(executor).execute(nn(any(Runnable::class.java)))
    }

    @Test
    fun `a round somebody else claimed costs the pool nothing`() {
        given(self.enqueue("g1", 1)).willReturn(false)

        service.submit("g1", 1)

        verify(executor, never()).execute(nn(any(Runnable::class.java)))
    }

    @Test
    fun `a full queue leaves the round pending for the sweep instead of failing`() {
        given(self.enqueue("g1", 1)).willReturn(true)
        given(executor.execute(nn(any(Runnable::class.java))))
            .willAnswer { throw java.util.concurrent.RejectedExecutionException("full") }

        service.submit("g1", 1)

        // The row stays PENDING and the sweep picks it up; nothing is marked
        // FAILED, because shedding load is not an analysis failure.
        verify(analysisService, never()).markFailed(nn(any()), nn(any()))
    }
}
