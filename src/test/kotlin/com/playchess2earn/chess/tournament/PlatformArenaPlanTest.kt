package com.playchess2earn.chess.tournament

import com.playchess2earn.chess.shared.chess.GameVariant
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant

/**
 * The house schedule (EG-737): what the platform's own arenas are and when.
 *
 * A pure plan — a window of time in, the arenas that start inside it out — so
 * the job that keeps the page filled can run as often as it likes and on as
 * many replicas as there are, and always ask for the same events.
 */
class PlatformArenaPlanTest {
    // A Wednesday.
    private val midnight = Instant.parse("2026-11-11T00:00:00Z")

    private fun day(from: Instant = midnight) = PlatformArenaPlan.arenasStartingIn(from, from.plus(Duration.ofDays(1)))

    private fun at(
        arenas: List<PlatformArena>,
        time: String,
    ) = arenas.single { it.startsAt == Instant.parse(time) }

    @Test
    fun `an arena starts on every hour that has no bigger event running`() {
        val arenas = day()

        assertThat(arenas.map { it.startsAt }).doesNotHaveDuplicates()
        assertThat(arenas).allSatisfy { assertThat(it.startsAt.epochSecond % 3600).isZero() }

        // 24 hours, less 19:00 (the daily blitz, from 18:00, still runs).
        assertThat(arenas).hasSize(23)
        assertThat(arenas.map { it.startsAt }).doesNotContain(Instant.parse("2026-11-11T19:00:00Z"))
    }

    @Test
    fun `the hourly arena turns through blitz, bullet, five-minute blitz and rapid`() {
        val arenas = day()

        assertThat(at(arenas, "2026-11-11T00:00:00Z")).extracting("name", "timeBaseMs", "timeIncrementMs", "durationMins")
            .containsExactly("Hourly Blitz Arena", 180_000, 2_000, 45)
        assertThat(at(arenas, "2026-11-11T01:00:00Z")).extracting("name", "timeBaseMs", "timeIncrementMs")
            .containsExactly("Hourly Bullet Arena", 60_000, 0)
        assertThat(at(arenas, "2026-11-11T02:00:00Z")).extracting("name", "timeBaseMs", "timeIncrementMs")
            .containsExactly("Hourly Blitz 5+0 Arena", 300_000, 0)
        assertThat(at(arenas, "2026-11-11T03:00:00Z")).extracting("name", "timeBaseMs", "timeIncrementMs")
            .containsExactly("Hourly Rapid Arena", 600_000, 0)
        assertThat(at(arenas, "2026-11-11T04:00:00Z").name).isEqualTo("Hourly Blitz Arena")
    }

    @Test
    fun `the evening has the daily blitz and then a variant, a different one each day`() {
        val wednesday = day()
        val thursday = day(midnight.plus(Duration.ofDays(1)))

        assertThat(at(wednesday, "2026-11-11T18:00:00Z")).extracting("name", "durationMins", "variant")
            .containsExactly("Daily Blitz Arena", 90, GameVariant.CLASSIC)

        val first = at(wednesday, "2026-11-11T20:00:00Z")
        val second = at(thursday, "2026-11-12T20:00:00Z")

        assertThat(first.variant).isNotEqualTo(GameVariant.CLASSIC)
        assertThat(second.variant).isNotEqualTo(GameVariant.CLASSIC).isNotEqualTo(first.variant)
        assertThat(first.name).endsWith("Arena").doesNotContain("Hourly")
    }

    @Test
    fun `the weekend has the weekly rapid and the weekly bullet`() {
        val saturday = day(Instant.parse("2026-11-14T00:00:00Z"))
        val sunday = day(Instant.parse("2026-11-15T00:00:00Z"))

        assertThat(at(saturday, "2026-11-14T15:00:00Z")).extracting("name", "timeBaseMs", "timeIncrementMs", "durationMins")
            .containsExactly("Weekly Rapid Arena", 600_000, 5_000, 120)
        // Two hours long: no hourly starts under it.
        assertThat(saturday.map { it.startsAt }).doesNotContain(Instant.parse("2026-11-14T16:00:00Z"))

        assertThat(at(sunday, "2026-11-15T15:00:00Z")).extracting("name", "timeBaseMs", "durationMins")
            .containsExactly("Weekly Bullet Arena", 60_000, 60)
        assertThat(day().map { it.name }).noneMatch { it.startsWith("Weekly") }
    }

    @Test
    fun `the same window always asks for the same events, whenever it is cut`() {
        val whole = PlatformArenaPlan.arenasStartingIn(midnight, midnight.plus(Duration.ofHours(36)))

        val inTwo =
            PlatformArenaPlan.arenasStartingIn(midnight, midnight.plus(Duration.ofMinutes(601))) +
                PlatformArenaPlan.arenasStartingIn(midnight.plus(Duration.ofMinutes(601)), midnight.plus(Duration.ofHours(36)))

        assertThat(inTwo).isEqualTo(whole)
        // The window is half-open: an arena starting at its end belongs to the next one.
        assertThat(PlatformArenaPlan.arenasStartingIn(midnight, midnight)).isEmpty()
    }
}
