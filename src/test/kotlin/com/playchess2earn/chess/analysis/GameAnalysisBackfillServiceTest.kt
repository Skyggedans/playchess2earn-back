package com.playchess2earn.chess.analysis

import com.playchess2earn.chess.game.GameStatus
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.chess.GameVariant
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyString
import org.mockito.ArgumentMatchers.eq
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import java.math.BigDecimal
import java.time.Instant
import java.util.Date

class GameAnalysisBackfillServiceTest {
    private val repository = mock(GameAnalysisRepository::class.java)
    private val autoService = mock(GameAnalysisAutoService::class.java)

    private fun service(
        enabled: Boolean = true,
        auto: AnalysisAutoProperties = AnalysisAutoProperties(),
    ) = GameAnalysisBackfillService(
        gameAnalysisRepository = repository,
        autoService = autoService,
        properties = AnalysisProperties(enabled = enabled),
        auto = auto,
        antiCheat = AntiCheatProperties(),
    )

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private fun round(
        gameId: String,
        number: Int,
    ) = object : RoundRef {
        override fun getGameId() = gameId

        override fun getRoundNumber() = number
    }

    private fun found(vararg rounds: RoundRef) {
        given(
            repository.findRoundsNeedingAnalysis(
                nn(any()),
                nn(any()),
                nn(any(Instant::class.java)),
                nn(any(Date::class.java)),
                nn(any(BigDecimal::class.java)),
                anyInt(),
                anyInt(),
                anyInt(),
            ),
        ).willReturn(rounds.toList())
    }

    private fun capturedMinBet(): BigDecimal {
        val minBet = ArgumentCaptor.forClass(BigDecimal::class.java)

        verify(repository).findRoundsNeedingAnalysis(
            nn(any()),
            nn(any()),
            nn(any(Instant::class.java)),
            nn(any(Date::class.java)),
            nn(minBet.capture()),
            anyInt(),
            anyInt(),
            anyInt(),
        )

        return minBet.value
    }

    @Test
    fun `with the engine off the sweep does not even ask`() {
        assertThat(service(enabled = false).sweep()).isZero()

        verifyNoInteractions(repository)
        verifyNoInteractions(autoService)
    }

    @Test
    fun `with the automation off the sweep does not even ask`() {
        val quiet = service(auto = AnalysisAutoProperties(enabled = false))

        assertThat(quiet.sweep()).isZero()

        verifyNoInteractions(repository)
    }

    @Test
    fun `each round it finds is handed to the same claim path the event uses`() {
        found(round("g1", 1), round("g2", 2))

        assertThat(service().sweep()).isEqualTo(2)

        verify(autoService).submit("g1", 1)
        verify(autoService).submit("g2", 2)
    }

    @Test
    fun `nothing waiting means nothing queued`() {
        found()

        assertThat(service().sweep()).isZero()

        verify(autoService, never()).submit(anyString(), anyInt())
    }

    @Test
    fun `staked-only becomes a stake floor of zero`() {
        found()

        service().sweep()

        // `bet > 0` — the same test the rest of the codebase uses for "there was
        // money on this".
        assertThat(capturedMinBet()).isEqualByComparingTo(BigDecimal.ZERO)
    }

    @Test
    fun `covering casual games drops the floor below any real stake`() {
        found()

        service(auto = AnalysisAutoProperties(stakedOnly = false)).sweep()

        assertThat(capturedMinBet()).isLessThan(BigDecimal.ZERO)
    }

    @Test
    fun `only real conclusions are swept, never cancellations`() {
        found()

        service().sweep()

        // A cancelled game has nothing to say about how anyone plays, and paying
        // an engine to look at one is pure waste.
        verify(repository).findRoundsNeedingAnalysis(
            nn(eq(GameStatus.FINISHED.map { it.name })),
            nn(any()),
            nn(any(Instant::class.java)),
            nn(any(Date::class.java)),
            nn(any(BigDecimal::class.java)),
            anyInt(),
            anyInt(),
            anyInt(),
        )

        assertThat(GameStatus.FINISHED.map { it.name }).doesNotContain(GameStatus.CANCEL.name)
    }

    @Test
    fun `the batch size is the ceiling handed to the query`() {
        found()

        val auto = AnalysisAutoProperties(sweepBatch = 7, variants = listOf(GameVariant.CLASSIC))

        service(auto = auto).sweep()

        verify(repository).findRoundsNeedingAnalysis(
            nn(any()),
            nn(any()),
            nn(any(Instant::class.java)),
            nn(any(Date::class.java)),
            nn(any(BigDecimal::class.java)),
            anyInt(),
            anyInt(),
            eq(7),
        )
    }
}
