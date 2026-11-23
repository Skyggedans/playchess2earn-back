package com.playchess2earn.chess.game

import com.playchess2earn.chess.game.dto.ProfileActivityDayDto
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.chess.Speed
import com.playchess2earn.chess.shared.chess.SpeedClassifier
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Date

/**
 * The strip of days under the profile's rating chart (EG-812): how many rounds
 * the player finished each day, and of what kind.
 *
 * Days are UTC calendar days, decided once here rather than in the viewer's
 * zone: the page is public, so one profile must read the same to everybody,
 * and the activity feed already buckets its day rows in UTC. The client draws
 * its rating points on the same UTC days so a point and its bar line up.
 *
 * A kind is `LobbyGame.isRated` split in two: a bet makes a round staked, a
 * free tournament round is rated, anything else is casual.
 */
@Service
class ProfileActivityService(
    private val profileActivityRepository: ProfileActivityRepository,
    private val clock: Clock = Clock.systemUTC(),
) {
    /**
     * The last [days] UTC days, today included, oldest first; a day with no
     * round is left out. [days] is clamped to `1..366`. [variant] and [speed]
     * each narrow it on their own: the profile's variant tabs span every clock
     * the variant was played on, and a classic tab is one speed.
     */
    @Transactional(readOnly = true)
    fun daily(
        userId: Long,
        days: Int,
        variant: GameVariant?,
        speed: Speed?,
    ): List<ProfileActivityDayDto> {
        val today = LocalDate.now(clock.withZone(ZoneOffset.UTC))
        val first = today.minusDays(days.coerceIn(1, MAX_DAYS) - 1L)
        val since = Date.from(first.atStartOfDay(ZoneOffset.UTC).toInstant())

        return profileActivityRepository
            .findDayRows(userId, GameStatus.FINISHED.map { it.name }, since)
            .filter { it.matches(variant, speed) }
            .groupBy { it.day }
            .toSortedMap()
            .map { (day, rows) ->
                ProfileActivityDayDto(
                    date = day,
                    staked = rows.roundsOf(Kind.STAKED),
                    rated = rows.roundsOf(Kind.RATED),
                    casual = rows.roundsOf(Kind.CASUAL),
                )
            }
    }

    private enum class Kind { STAKED, RATED, CASUAL }

    private fun ProfileActivityDayRow.kind(): Kind =
        when {
            staked -> Kind.STAKED
            GameType.valueOf(gameType) == GameType.TOURNAMENT -> Kind.RATED
            else -> Kind.CASUAL
        }

    private fun List<ProfileActivityDayRow>.roundsOf(kind: Kind): Int = filter { it.kind() == kind }.sumOf { it.rounds }.toInt()

    private fun ProfileActivityDayRow.matches(
        variant: GameVariant?,
        speed: Speed?,
    ): Boolean {
        if (variant != null && GameVariant.valueOf(this.variant) != variant) return false

        if (speed == null) return true

        return SpeedClassifier.classify(GameTimeLimit.valueOf(timeLimit), timeBase, timeIncrement) == speed
    }

    private companion object {
        /** A year, and the leap day. */
        const val MAX_DAYS = 366
    }
}
