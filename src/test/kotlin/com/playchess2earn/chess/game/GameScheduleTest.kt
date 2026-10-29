package com.playchess2earn.chess.game

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import jakarta.persistence.OptimisticLockException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyDouble
import org.mockito.ArgumentMatchers.anyString
import org.mockito.ArgumentMatchers.eq
import org.mockito.BDDMockito.given
import org.mockito.BDDMockito.willThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.slf4j.LoggerFactory
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.data.redis.core.ZSetOperations
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor

/**
 * The per-second sweeps hand each due game to the async executor. A check
 * that fails there -- an optimistic-lock race with a move, a Redis hiccup --
 * used to vanish: the Future was discarded, so nothing was logged and the
 * next tick retried in silence. It is a WARN line now, and the other due games
 * in the same tick are still checked.
 */
class GameScheduleTest {
    private val gameService = mock(GameService::class.java)

    @Suppress("UNCHECKED_CAST")
    private val redisTemplate = mock(RedisTemplate::class.java) as RedisTemplate<String, Any>

    @Suppress("UNCHECKED_CAST")
    private val zSet = mock(ZSetOperations::class.java) as ZSetOperations<String, Any>

    /** Runs each task on the calling thread, so the test sees the outcome at once. */
    private val executor =
        ThreadPoolTaskExecutor().apply {
            corePoolSize = 1
            initialize()
        }

    private val schedule = GameSchedule(gameService, executor, redisTemplate)

    private val appender = ListAppender<ILoggingEvent>()
    private val logger = LoggerFactory.getLogger(GameSchedule::class.java) as Logger

    @BeforeEach
    fun setUp() {
        appender.start()
        logger.addAppender(appender)
        given(redisTemplate.opsForZSet()).willReturn(zSet)
    }

    @AfterEach
    fun tearDown() {
        logger.detachAppender(appender)
        executor.shutdown()
    }

    @Test
    fun `a timer check that fails is logged and does not stop the other due games`() {
        given(zSet.rangeByScore(anyString(), anyDouble(), anyDouble())).willReturn(linkedSetOf<Any>("g1", "g2"))
        given(gameService.checkGameTimers("g1")).willThrow(OptimisticLockException("games row moved"))

        assertThatCode { schedule.gameTimersChecker() }.doesNotThrowAnyException()
        drain()

        verify(gameService).checkGameTimers("g2")

        val warning = appender.list.single { it.level == Level.WARN }

        assertThat(warning.formattedMessage).contains("g1").contains("games row moved")
    }

    @Test
    fun `a disconnect check that fails is logged the same way`() {
        given(zSet.rangeByScore(anyString(), anyDouble(), anyDouble())).willReturn(linkedSetOf<Any>("g1"))
        given(gameService.checkDisconnectDeadline("g1")).willThrow(IllegalStateException("redis gone"))

        assertThatCode { schedule.disconnectDeadlineChecker() }.doesNotThrowAnyException()
        drain()

        val warning = appender.list.single { it.level == Level.WARN }

        assertThat(warning.formattedMessage).contains("g1").contains("redis gone")
    }

    @Test
    fun `the first-move sweep checks every game whose first move is overdue`() {
        // Its own index: a first move falls due with no clock running, so
        // neither of the other two sweeps would ever reach the game.
        given(zSet.rangeByScore(anyString(), anyDouble(), anyDouble())).willReturn(linkedSetOf<Any>("g1", "g2"))
        given(gameService.checkFirstMoveDeadline("g1")).willThrow(IllegalStateException("redis gone"))

        assertThatCode { schedule.firstMoveDeadlineChecker() }.doesNotThrowAnyException()
        drain()

        verify(zSet).rangeByScore(eq(GameService.FIRST_MOVE_DEADLINES), anyDouble(), anyDouble())
        verify(gameService).checkFirstMoveDeadline("g2")
        assertThat(appender.list.single { it.level == Level.WARN }.formattedMessage).contains("g1").contains("redis gone")
    }

    @Test
    fun `the capture sweep checks every game whose lapse has run out, and a failure is a WARN line`() {
        // Its own index, as the disconnect windows have theirs: a lapse runs
        // out on its own clock, whatever the other deadlines of the game say.
        given(zSet.rangeByScore(anyString(), anyDouble(), anyDouble())).willReturn(linkedSetOf<Any>("g1", "g2"))
        given(gameService.checkCaptureDeadline("g1")).willThrow(IllegalStateException("livekit gone"))

        assertThatCode { schedule.captureDeadlineChecker() }.doesNotThrowAnyException()
        drain()

        verify(zSet).rangeByScore(eq(GameCaptureLapses.CAPTURE_DEADLINES), anyDouble(), anyDouble())
        verify(gameService).checkCaptureDeadline("g2")
        assertThat(appender.list.single { it.level == Level.WARN }.formattedMessage).contains("g1").contains("livekit gone")
    }

    @Test
    fun `at boot the clock index is put back from the saved games, not from the payloads in Redis`() {
        // EG-518: the boot used to index every payload it found, over the
        // entry a move had just written on the other replica.
        schedule.reconcileClocksOnStartup()

        verify(gameService).reconcileClocks()
    }

    @Test
    fun `the clock index is put back in step on every tick, and a failure is a WARN line`() {
        willThrow(IllegalStateException("db gone")).given(gameService).reconcileClocks()

        assertThatCode { schedule.clockReconciler() }.doesNotThrowAnyException()

        verify(gameService).reconcileClocks()
        assertThat(appender.list.single { it.level == Level.WARN }.formattedMessage).contains("db gone")
    }

    /** The executor is real; wait for what it was handed. */
    private fun drain() {
        executor.threadPoolExecutor.shutdown()
        executor.threadPoolExecutor.awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS)
    }
}
