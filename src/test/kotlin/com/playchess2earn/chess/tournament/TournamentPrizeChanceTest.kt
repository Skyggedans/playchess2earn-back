package com.playchess2earn.chess.tournament

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant

/**
 * The one place in this zone where the product decides something rather than
 * reports it: the design draws a percentage and never says what it means.
 *
 * These pin the edges of the model — the two answers that would be actively
 * misleading if wrong (a hopeless chase reading as hopeful, a settled lead
 * reading as precarious), and the boundaries where it stops answering at all.
 */
class TournamentPrizeChanceTest {
    private val start = Instant.parse("2026-08-28T18:00:00Z")

    // 3+0 blitz: about six minutes a game before any pairing wait.
    private val base = 180_000
    private val increment = 0

    @Test
    fun `needing more points than can still be won is nought`() {
        // Ten minutes left at roughly five minutes a game is two games — four
        // points at the undoubled rate — and the gap is nine.
        val chance = estimate(now = start.plus(Duration.ofMinutes(50)), gamesPlayed = 10, gap = 9)

        assertThat(chance).isZero()
    }

    @Test
    fun `needing one point with most of the event left is nearly certain`() {
        val chance = estimate(now = start.plus(Duration.ofMinutes(5)), gamesPlayed = 1, gap = 1)

        assertThat(chance).isGreaterThan(80)
    }

    @Test
    fun `the estimate falls as the gap grows`() {
        val near = estimate(now = start.plus(Duration.ofMinutes(20)), gamesPlayed = 4, gap = 2)
        val far = estimate(now = start.plus(Duration.ofMinutes(20)), gamesPlayed = 4, gap = 8)

        assertThat(near).isGreaterThan(far)
    }

    @Test
    fun `a comfortable cushion inside the zone reads high, a bare one does not`() {
        val comfortable = estimate(now = start.plus(Duration.ofMinutes(50)), gamesPlayed = 10, gap = null, cushion = 8)
        val bare = estimate(now = start.plus(Duration.ofMinutes(50)), gamesPlayed = 10, gap = null, cushion = 1)

        assertThat(comfortable).isGreaterThan(bare)
        assertThat(bare).isLessThan(50)
    }

    @Test
    fun `once there is no time for another game the board is closed`() {
        // Inside the zone with seconds left is as good as won; outside it, lost.
        val inside = estimate(now = start.plus(Duration.ofMinutes(59)), gamesPlayed = 10, gap = null, cushion = 1)
        val outside = estimate(now = start.plus(Duration.ofMinutes(59)), gamesPlayed = 10, gap = 1)

        assertThat(inside).isEqualTo(100)
        assertThat(outside).isZero()
    }

    @Test
    fun `an event that has not started or is over has nothing to estimate`() {
        assertThat(
            TournamentPrizeChance.estimate(
                now = start,
                startedAt = null,
                endsAt = start.plus(Duration.ofHours(1)),
                gamesPlayed = 0,
                timeBaseMs = base,
                timeIncrementMs = increment,
                pointsToPrizeZone = 3,
                cushion = null,
            ),
        ).isNull()

        assertThat(estimate(now = start.plus(Duration.ofHours(2)), gamesPlayed = 5, gap = 3)).isNull()
    }

    @Test
    fun `a player with no games yet is estimated from the time control`() {
        // No pace of their own to measure, so the clock has to stand in — and it
        // must still produce an answer rather than divide by zero.
        val chance = estimate(now = start.plus(Duration.ofMinutes(1)), gamesPlayed = 0, gap = 2)

        assertThat(chance).isNotNull().isBetween(0, 100)
    }

    private fun estimate(
        now: Instant,
        gamesPlayed: Int,
        gap: Int?,
        cushion: Int? = null,
    ): Int? =
        TournamentPrizeChance.estimate(
            now = now,
            startedAt = start,
            endsAt = start.plus(Duration.ofHours(1)),
            gamesPlayed = gamesPlayed,
            timeBaseMs = base,
            timeIncrementMs = increment,
            pointsToPrizeZone = gap,
            cushion = cushion,
        )
}
