package com.playchess2earn.chess.analysis

import com.fasterxml.jackson.databind.ObjectMapper
import com.playchess2earn.chess.game.Game
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.game.GameStatus
import com.playchess2earn.chess.game.LichessMapper
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.event.AnalyzeGameEvent
import com.playchess2earn.chess.shared.replica.Replica
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyBoolean
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.domain.Limit
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Optional
import java.util.concurrent.CountDownLatch

/**
 * Every way a round reaches the analysis pool, when the pool says no, and what a
 * run does before it calls the engine (EG-529).
 *
 * A full pool throws `TaskRejectedException` from `execute`. From the
 * after-commit listener that is an error after the player's request already
 * succeeded; the row is PENDING and the recovery pass is what picks it up, so
 * the rejection is the pressure valve, not a failure.
 */
class GameAnalysisSubmissionTest {
    private val repository = mock(GameAnalysisRepository::class.java)
    private val gameRepository = mock(GameRepository::class.java)
    private val client = mock(AnalysisEngineClient::class.java)
    private val self = mock(GameAnalysisService::class.java)
    private val events = mock(ApplicationEventPublisher::class.java)
    private val replica = mock(Replica::class.java).also { given(it.id).willReturn("replica-a") }
    private val now: Instant = Instant.parse("2026-10-08T12:00:00Z")

    private val release = CountDownLatch(1)
    private val pools = mutableListOf<ThreadPoolTaskExecutor>()

    @AfterEach
    fun tearDown() {
        release.countDown()
        pools.forEach { it.shutdown() }
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    /** One thread, one queue slot, both taken: the next execute is refused. */
    private fun fullPool(): ThreadPoolTaskExecutor =
        ThreadPoolTaskExecutor()
            .apply {
                corePoolSize = 1
                maxPoolSize = 1
                queueCapacity = 1
                setWaitForTasksToCompleteOnShutdown(true)
                setAwaitTerminationSeconds(10)
                initialize()
            }.also { pool ->
                pools += pool
                repeat(2) { pool.execute { release.await() } }
            }

    private fun service(pool: ThreadPoolTaskExecutor = mock(ThreadPoolTaskExecutor::class.java)): GameAnalysisService =
        GameAnalysisService(
            client = client,
            fenReplay = FenReplay(object : LichessMapper() {}),
            gameAnalysisRepository = repository,
            gameRepository = gameRepository,
            objectMapper = ObjectMapper(),
            positionEvaluationRepository = mock(PositionEvaluationRepository::class.java),
            properties = AnalysisProperties(enabled = true),
            autoProperties = AnalysisAutoProperties(),
            antiCheat = AntiCheatProperties(),
            eventPublisher = events,
            analysisExecutor = pool,
            replica = replica,
            clock = Clock.fixed(now, ZoneOffset.UTC),
            self = self,
        )

    private val inputs =
        GameAnalysisService.AnalysisInputs(variant = "chess", fens = listOf("fen"), sans = listOf("e4"), ucis = listOf("e2e4"))

    // --- a full pool -------------------------------------------------------

    @Test
    fun `a full pool leaves an on-demand round pending instead of throwing after the commit`() {
        assertThatCode { service(fullPool()).onAnalyzeGame(AnalyzeGameEvent("g1", 1)) }.doesNotThrowAnyException()

        // The row getAnalysis saved stays PENDING: nothing marks it failed.
        verifyNoInteractions(repository)
        verify(self, never()).markFailed(nn(any()), nn(any()))
    }

    @Test
    fun `a full pool leaves an automatic round pending instead of throwing`() {
        val autoSelf = mock(GameAnalysisAutoService::class.java)
        given(autoSelf.enqueue("g1", 1)).willReturn(true)
        val auto =
            GameAnalysisAutoService(
                gameAnalysisRepository = repository,
                gameAnalysisService = self,
                properties = AnalysisProperties(enabled = true),
                auto = AnalysisAutoProperties(),
                antiCheat = AntiCheatProperties(),
                analysisExecutor = fullPool(),
                self = autoSelf,
            )

        assertThatCode { auto.submit("g1", 1) }.doesNotThrowAnyException()

        verify(self, never()).markFailed(nn(any()), nn(any()))
    }

    @Test
    fun `a pass reads no more rounds than the pool has room for`() {
        // Production's shape, 96 of its 104 slots taken.
        val pool =
            ThreadPoolTaskExecutor()
                .apply {
                    corePoolSize = 2
                    maxPoolSize = 4
                    queueCapacity = 100
                    setWaitForTasksToCompleteOnShutdown(true)
                    setAwaitTerminationSeconds(10)
                    initialize()
                }.also { pool ->
                    pools += pool
                    repeat(96) { pool.execute { release.await() } }
                }
        given(repository.findRecoverable(anyBoolean(), nn(any(Limit::class.java)))).willReturn(emptyList())

        service(pool).recoverPendingAnalyses()

        verify(repository).findRecoverable(true, Limit.of(8))
    }

    // --- the claim ---------------------------------------------------------

    @Test
    fun `a round another replica has claimed is not analysed again`() {
        given(repository.claim(anyString(), anyInt(), anyString(), nn(any(Instant::class.java)))).willReturn(0)
        given(self.loadInputs(nn(any()))).willReturn(inputs)

        service().runAnalysis(AnalyzeGameEvent("g1", 1))

        verify(client, never()).analyzeGame(nn(any()))
        verify(self, never()).store(nn(any()), nn(any()), nn(any()), nn(any()))
        verify(self, never()).markFailed(nn(any()), nn(any()))
    }

    @Test
    fun `a run claims the round as this replica, and finishes it under that claim`() {
        given(repository.claim(anyString(), anyInt(), anyString(), nn(any(Instant::class.java)))).willReturn(1)
        given(self.loadInputs(nn(any()))).willReturn(inputs)
        given(client.analyzeGame(nn(any()))).willReturn(AnalyzeGameResponse(engine = "test"))

        service().runAnalysis(AnalyzeGameEvent("g1", 1))

        verify(repository).claim("g1", 1, "replica-a", now)
        val claim = ArgumentCaptor.forClass(AnalysisClaim::class.java)
        verify(self).store(nn(any()), nn(claim.capture()), nn(any()), nn(any()))
        assertThat(claim.value).isEqualTo(AnalysisClaim(by = "replica-a", at = now))
    }

    @Test
    fun `a claimed run that fails is marked failed under its claim`() {
        given(repository.claim(anyString(), anyInt(), anyString(), nn(any(Instant::class.java)))).willReturn(1)
        given(self.loadInputs(nn(any()))).willReturn(inputs)
        given(client.analyzeGame(nn(any()))).willAnswer { throw IllegalStateException("engine down") }

        service().runAnalysis(AnalyzeGameEvent("g1", 1))

        verify(self).markFailed(AnalyzeGameEvent("g1", 1), AnalysisClaim(by = "replica-a", at = now))
    }

    @Test
    fun `a round some replica is running reads as pending and is not queued again`() {
        val game = mock(Game::class.java)
        given(game.currentRoundNumber).willReturn(1)
        given(game.status).willReturn(GameStatus.FINISH)
        given(gameRepository.findById("g1")).willReturn(Optional.of(game))
        given(repository.findById(GameAnalysisId("g1", 1)))
            .willReturn(Optional.of(GameAnalysis(gameId = "g1", roundNumber = 1, status = GameAnalysisStatus.RUNNING)))

        val dto = service().getAnalysis("g1", 1)

        assertThat(dto.status).isEqualTo("PENDING")
        verify(repository, never()).save(nn(any(GameAnalysis::class.java)))
        verifyNoInteractions(events)
    }
}
