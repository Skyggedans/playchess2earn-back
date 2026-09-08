package com.playchess2earn.chess.player

import com.playchess2earn.chess.game.WatchEarnerRow
import com.playchess2earn.chess.game.WatchHighlightsRepository
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Date

/**
 * The weekly rail: which week it is, and what the arrow is comparing.
 *
 * The week boundary is the whole point of this bean — a rail that resets on the
 * reader's Monday rather than a shared one gives two people different totals for
 * the same games — so a fixed clock right on the edge is the first test.
 */
class PlayerTopEarnersCacheTest {
    private val highlights = mock(WatchHighlightsRepository::class.java)
    private val users = mock(UserRepository::class.java)

    @Test
    fun `the window starts on Monday UTC`() {
        // Wednesday.
        val cache = cacheAt("2026-08-19T09:30:00Z")

        given(highlights.findTopEarners(nn(any()), nn(any()), anyInt())).willReturn(emptyList())

        cache.getWeeklyTopEarners()

        assertThat(sinceAskedFor()).isEqualTo(Date.from(Instant.parse("2026-08-17T00:00:00Z")))
    }

    @Test
    fun `a Sunday night still belongs to the week that is ending`() {
        val cache = cacheAt("2026-08-23T23:59:59Z")

        given(highlights.findTopEarners(nn(any()), nn(any()), anyInt())).willReturn(emptyList())

        cache.getWeeklyTopEarners()

        assertThat(sinceAskedFor()).isEqualTo(Date.from(Instant.parse("2026-08-17T00:00:00Z")))
    }

    @Test
    fun `the rail asks for six rows, not the hub's five`() {
        val cache = cacheAt("2026-08-19T09:30:00Z")

        given(highlights.findTopEarners(nn(any()), nn(any()), anyInt())).willReturn(emptyList())

        cache.getWeeklyTopEarners()

        val limit = ArgumentCaptor.forClass(Int::class.java)

        verify(highlights).findTopEarners(nn(any()), nn(any()), limit.capture())
        assertThat(limit.value).isEqualTo(6)
    }

    @Test
    fun `the delta is this week minus last week`() {
        val cache = cacheAt("2026-08-19T09:30:00Z")

        given(highlights.findTopEarners(nn(any()), nn(any()), anyInt())).willReturn(listOf(earner(7, "412.00")))
        given(highlights.findEarningsBetween(nn(any()), nn(any()), nn(any()), nn(any())))
            .willReturn(listOf(earner(7, "450.00")))
        given(users.findAllById(nn(any()))).willReturn(listOf(user(7, "zugzwang_zoe", title = "WIM")))

        val row = cache.getWeeklyTopEarners().rows.single()

        assertThat(row.earned).isEqualByComparingTo("412.00")
        assertThat(row.delta).isEqualByComparingTo("-38.00")
        assertThat(row.rank).isEqualTo(1)
        assertThat(row.title).isEqualTo("WIM")
    }

    @Test
    fun `a newcomer's delta is their whole week`() {
        val cache = cacheAt("2026-08-19T09:30:00Z")

        given(highlights.findTopEarners(nn(any()), nn(any()), anyInt())).willReturn(listOf(earner(7, "412.00")))
        // Absent last week means they made nothing then, not that we cannot say.
        given(highlights.findEarningsBetween(nn(any()), nn(any()), nn(any()), nn(any()))).willReturn(emptyList())
        given(users.findAllById(nn(any()))).willReturn(listOf(user(7, "zugzwang_zoe")))

        assertThat(cache.getWeeklyTopEarners().rows.single().delta).isEqualByComparingTo("412.00")
    }

    @Test
    fun `an empty week stays empty rather than padding to six`() {
        val cache = cacheAt("2026-08-19T09:30:00Z")

        given(highlights.findTopEarners(nn(any()), nn(any()), anyInt())).willReturn(emptyList())

        val rail = cache.getWeeklyTopEarners()

        assertThat(rail.rows).isEmpty()
        assertThat(rail.period).isEqualTo("week")
        // And no second query goes out for a comparison nobody asked for.
        verify(highlights, org.mockito.Mockito.never())
            .findEarningsBetween(nn(any()), nn(any()), nn(any()), nn(any()))
    }

    @Test
    fun `the previous window is the seven days before this one`() {
        val cache = cacheAt("2026-08-19T09:30:00Z")

        given(highlights.findTopEarners(nn(any()), nn(any()), anyInt())).willReturn(listOf(earner(7, "412.00")))
        given(highlights.findEarningsBetween(nn(any()), nn(any()), nn(any()), nn(any()))).willReturn(emptyList())
        given(users.findAllById(nn(any()))).willReturn(listOf(user(7, "zugzwang_zoe")))

        cache.getWeeklyTopEarners()

        val from = ArgumentCaptor.forClass(Date::class.java)
        val to = ArgumentCaptor.forClass(Date::class.java)

        verify(highlights).findEarningsBetween(nn(any()), nn(from.capture()), nn(to.capture()), nn(any()))
        assertThat(from.value).isEqualTo(Date.from(Instant.parse("2026-08-10T00:00:00Z")))
        assertThat(to.value).isEqualTo(Date.from(Instant.parse("2026-08-17T00:00:00Z")))
    }

    // ---------------------------------------------------------------- fixtures

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private fun cacheAt(instant: String) =
        PlayerTopEarnersCache(highlights, users, Clock.fixed(Instant.parse(instant), ZoneOffset.UTC))

    private fun sinceAskedFor(): Date {
        val since = ArgumentCaptor.forClass(Date::class.java)

        verify(highlights).findTopEarners(nn(any()), nn(since.capture()), anyInt())

        return since.value
    }

    private fun earner(id: Long, profit: String) =
        object : WatchEarnerRow {
            override val userId = id
            override val nickname = "player_$id"
            override val avatarUrl: String? = null
            override val games = 14L
            override val wins = 11L
            override val profit = BigDecimal(profit)
        }

    private fun user(id: Long, nickname: String, title: String? = null) =
        User(
            id = id,
            email = "$nickname@example.com",
            nickname = nickname,
            roles = listOf(UserRole.USER),
            rating = 2176,
            title = title,
            country = "NO",
            enabled = true,
        )
}
