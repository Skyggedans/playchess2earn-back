package com.playchess2earn.chess.tournament

import com.playchess2earn.chess.shared.chess.GameVariant
import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit

/** One arena of the house schedule: what it is and when it starts. */
data class PlatformArena(
    val name: String,
    val variant: GameVariant,
    val timeBaseMs: Int,
    val timeIncrementMs: Int,
    val startsAt: Instant,
    val durationMins: Int,
) {
    val endsAt: Instant get() = startsAt.plus(Duration.ofMinutes(durationMins.toLong()))
}

/**
 * The platform's own arenas, and when each starts (EG-737).
 *
 * The tournaments page was empty unless a player made an event. This is the
 * schedule that fills it, after the shape lichess made familiar — hourly,
 * daily, weekly — and scaled to a site with few players online: **one arena at
 * a time**, not four in parallel, so the few who are there meet in the same
 * event instead of each sitting alone in their own.
 *
 * - every hour, on the hour, 45 minutes, turning through four time controls;
 * - 18:00 UTC, the Daily Blitz, 90 minutes;
 * - 20:00 UTC, a variant, a different one each day;
 * - Saturday and Sunday 15:00 UTC, the Weekly Rapid and the Weekly Bullet.
 *
 * A bigger event takes the hour it starts in, and an hourly never starts while
 * one is still running.
 *
 * Pure: a window of time in, the arenas starting inside it out. It reads no
 * clock and no database, so the job that keeps the page filled can ask as
 * often as it likes, from as many replicas as there are, and always be told
 * the same events — an arena is identified by its name and its start.
 */
object PlatformArenaPlan {
    private const val HOURLY_MINS = 45

    private data class Clock(
        val name: String,
        val baseMs: Int,
        val incrementMs: Int,
    )

    private val HOURLY =
        listOf(
            Clock("Hourly Blitz Arena", 180_000, 2_000),
            Clock("Hourly Bullet Arena", 60_000, 0),
            Clock("Hourly Blitz 5+0 Arena", 300_000, 0),
            Clock("Hourly Rapid Arena", 600_000, 0),
        )

    private val VARIANTS =
        listOf(
            "Crazyhouse Arena" to GameVariant.CRAZY_HOUSE,
            "Chess960 Arena" to GameVariant.CHESS_960,
            "King of the Hill Arena" to GameVariant.KING_OF_HILL,
            "Three-check Arena" to GameVariant.THREE_CHECK,
        )

    /** The arenas that start in `[from, to)`, in order of start. */
    fun arenasStartingIn(
        from: Instant,
        to: Instant,
    ): List<PlatformArena> {
        val arenas = mutableListOf<PlatformArena>()
        var hour = from.atZone(ZoneOffset.UTC).truncatedTo(ChronoUnit.HOURS)

        if (hour.toInstant().isBefore(from)) hour = hour.plusHours(1)

        while (hour.toInstant().isBefore(to)) {
            arenaAt(hour)?.let(arenas::add)
            hour = hour.plusHours(1)
        }

        return arenas
    }

    /** What starts at [hour], if anything does. */
    private fun arenaAt(hour: ZonedDateTime): PlatformArena? {
        featuredAt(hour)?.let { return it }

        // Still under a bigger event that began in one of the two hours before
        // (none runs longer than two): the room is taken.
        val isTaken =
            (1L..2L).any { back ->
                featuredAt(hour.minusHours(back))?.endsAt?.isAfter(hour.toInstant()) == true
            }

        if (isTaken) return null

        val clock = HOURLY[hour.hour % HOURLY.size]

        return PlatformArena(
            name = clock.name,
            variant = GameVariant.CLASSIC,
            timeBaseMs = clock.baseMs,
            timeIncrementMs = clock.incrementMs,
            startsAt = hour.toInstant(),
            durationMins = HOURLY_MINS,
        )
    }

    /** The daily or weekly event that starts at [hour], if one does. */
    private fun featuredAt(hour: ZonedDateTime): PlatformArena? {
        val startsAt = hour.toInstant()

        return when {
            hour.hour == 15 && hour.dayOfWeek == DayOfWeek.SATURDAY ->
                PlatformArena("Weekly Rapid Arena", GameVariant.CLASSIC, 600_000, 5_000, startsAt, 120)

            hour.hour == 15 && hour.dayOfWeek == DayOfWeek.SUNDAY ->
                PlatformArena("Weekly Bullet Arena", GameVariant.CLASSIC, 60_000, 0, startsAt, 60)

            hour.hour == 18 ->
                PlatformArena("Daily Blitz Arena", GameVariant.CLASSIC, 180_000, 2_000, startsAt, 90)

            hour.hour == 20 -> {
                val (name, variant) = VARIANTS[(hour.toLocalDate().toEpochDay() % VARIANTS.size).toInt()]

                PlatformArena(name, variant, 180_000, 2_000, startsAt, 60)
            }

            else -> null
        }
    }
}
