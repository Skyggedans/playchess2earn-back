package com.playchess2earn.chess.clienterror

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.slf4j.LoggerFactory
import org.springframework.dao.DataAccessResourceFailureException

/**
 * The tick itself: a failing sweep is a WARN line, not an exception out of
 * the shared single-threaded scheduler that every other job runs on.
 */
class ClientErrorRetentionScheduleTest {
    private val service = mock(ClientErrorService::class.java)
    private val schedule = ClientErrorRetentionSchedule(service)

    private val appender = ListAppender<ILoggingEvent>()
    private val logger = LoggerFactory.getLogger(ClientErrorRetentionSchedule::class.java) as Logger

    @BeforeEach
    fun setUp() {
        appender.start()
        logger.addAppender(appender)
    }

    @AfterEach
    fun tearDown() {
        logger.detachAppender(appender)
    }

    @Test
    fun `a tick runs the sweep`() {
        given(service.sweep()).willReturn(3)

        schedule.sweep()

        verify(service).sweep()
        assertThat(appender.list).isEmpty()
    }

    @Test
    fun `a failing sweep is logged, not thrown`() {
        given(service.sweep()).willThrow(DataAccessResourceFailureException("db down"))

        assertThatCode { schedule.sweep() }.doesNotThrowAnyException()

        val warning = appender.list.single { it.level == Level.WARN }

        assertThat(warning.formattedMessage).contains("db down")
    }
}
