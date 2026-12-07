package com.playchess2earn.chess.game

import com.playchess2earn.chess.shared.config.JacksonMapper
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyList
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Date

/**
 * The rail's two windows, and the shape it goes over the wire in.
 *
 * The windows are the part worth pinning: "biggest pools in the last 24h" and
 * "biggest winnings since 00:00 UTC" are different questions, and computing
 * either one in SQL would compute it in the database session's zone rather than
 * the one the timestamps were written in.
 */
class WatchHighlightsCacheTest {
    private val repository = mock(WatchHighlightsRepository::class.java)

    /** Half past noon UTC, so a day boundary is unambiguously behind us. */
    private val now: Instant = Instant.parse("2026-08-23T12:30:00Z")

    private val clock = Clock.fixed(now, ZoneOffset.UTC)

    private fun <T> nn(value: T?): T = value as T

    private fun cache() = WatchHighlightsCache(repository, clock)

    private fun poolRow(gameId: String, pool: String, isLive: Boolean) =
        object : WatchPoolRow {
            override val gameId = gameId
            override val whiteNickname: String? = "kingslayer_x"
            override val blackNickname: String? = "angryswan732"
            override val variant = "CRAZY_HOUSE"
            override val pool: BigDecimal = BigDecimal(pool)
            override val live = isLive
            override val whiteIsBot = false
            override val blackIsBot = false
        }

    private fun earnerRow(nickname: String, profit: String) =
        object : WatchEarnerRow {
            override val userId = 7L
            override val nickname = nickname
            override val avatarUrl: String? = null
            override val games = 14L
            override val wins = 11L
            override val profit: BigDecimal = BigDecimal(profit)
        }

    @Test
    fun poolsLookBackADay() {
        cache().getHighlights()

        val since = ArgumentCaptor.forClass(Date::class.java)

        verify(repository).findTopPools(anyList(), anyList(), nn(since.capture()), anyInt())

        assertThat(since.value.toInstant()).isEqualTo(now.minusSeconds(24 * 3600))
    }

    @Test
    fun earningsResetAtMidnightUtc() {
        cache().getHighlights()

        val since = ArgumentCaptor.forClass(Date::class.java)

        verify(repository).findTopEarners(anyList(), nn(since.capture()), anyInt())

        assertThat(since.value.toInstant()).isEqualTo(Instant.parse("2026-08-23T00:00:00Z"))
    }

    @Test
    fun rowsAreRankedInTheOrderTheQueryReturnedThem() {
        given(repository.findTopPools(anyList(), anyList(), nn(any()), anyInt()))
            .willReturn(listOf(poolRow("g1", "2140", true), poolRow("g2", "1480", false)))
        given(repository.findTopEarners(anyList(), nn(any()), anyInt()))
            .willReturn(listOf(earnerRow("zugzwang_zoe", "412"), earnerRow("rook_lift", "95")))

        val highlights = cache().getHighlights()

        assertThat(highlights.topPools).extracting<Int> { it.rank }.containsExactly(1, 2)
        assertThat(highlights.topPools.first().live).isTrue()
        assertThat(highlights.topEarners).extracting<Int> { it.rank }.containsExactly(1, 2)
    }

    @Test
    fun theWireShapeIsTheOneTheClientDecodes() {
        given(repository.findTopPools(anyList(), anyList(), nn(any()), anyInt()))
            .willReturn(listOf(poolRow("g1", "2140", true)))
        given(repository.findTopEarners(anyList(), nn(any()), anyInt()))
            .willReturn(listOf(earnerRow("zugzwang_zoe", "412")))

        val json = JacksonMapper().mapper().writeValueAsString(cache().getHighlights())

        assertThat(json).contains("\"topPools\"", "\"topEarners\"")
        assertThat(json).contains("\"gameId\":\"g1\"", "\"variant\":\"CRAZY_HOUSE\"", "\"live\":true")
        assertThat(json).contains("\"nickname\":\"zugzwang_zoe\"", "\"games\":14", "\"wins\":11")
        // A win rate is the client's arithmetic: two numbers cannot disagree.
        assertThat(json).doesNotContain("winPercent")
    }

    private fun <T> any(): T? = org.mockito.ArgumentMatchers.any()
}
