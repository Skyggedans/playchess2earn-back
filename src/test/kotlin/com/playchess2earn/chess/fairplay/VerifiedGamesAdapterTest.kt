package com.playchess2earn.chess.fairplay

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Date

/**
 * The number the home page's anti-cheat card puts in front of players.
 *
 * Two things are worth pinning: which day it means, and that publishing it every
 * five seconds does not query every five seconds.
 */
class VerifiedGamesAdapterTest {
    private val reports = mock(FairPlayReportRepository::class.java)

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private fun adapter(at: String) =
        VerifiedGamesAdapter(reports, Clock.fixed(Instant.parse(at), ZoneOffset.UTC))

    @Test
    fun `the window opens at UTC midnight, not twenty-four hours ago`() {
        given(reports.countVerifiedGamesSince(nn(any(Date::class.java)))).willReturn(7L)

        adapter("2026-08-23T12:00:00Z").verifiedGamesToday()

        val since = ArgumentCaptor.forClass(Date::class.java)

        verify(reports).countVerifiedGamesSince(nn(since.capture()))
        assertThat(since.value.toInstant()).isEqualTo(Instant.parse("2026-08-23T00:00:00Z"))
    }

    @Test
    fun `the count is what the repository says`() {
        given(reports.countVerifiedGamesSince(nn(any(Date::class.java)))).willReturn(12450L)

        assertThat(adapter("2026-08-23T12:00:00Z").verifiedGamesToday()).isEqualTo(12450L)
    }

    @Test
    fun `a second ask inside the memo window does not reach the database`() {
        given(reports.countVerifiedGamesSince(nn(any(Date::class.java)))).willReturn(12450L)

        val adapter = adapter("2026-08-23T12:00:00Z")

        // The live pulse ticks every five seconds; this figure moves in minutes.
        repeat(4) { adapter.verifiedGamesToday() }

        verify(reports, times(1)).countVerifiedGamesSince(nn(any(Date::class.java)))
    }
}
