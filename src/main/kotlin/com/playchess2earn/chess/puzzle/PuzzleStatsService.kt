package com.playchess2earn.chess.puzzle

import com.playchess2earn.chess.shared.event.PuzzleSolvedEvent
import com.playchess2earn.chess.user.User
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.time.Clock
import java.time.LocalDate

/**
 * Keeps each user's running puzzle totals and day streak.
 *
 * Maintained incrementally rather than aggregated on read because the hub is the
 * feature's landing screen and would otherwise scan the whole attempts table on
 * every visit.
 *
 * The streak is a *calendar day* streak: solving twice in one day does not
 * advance it, and a gap of one clear day breaks it. [Clock] is injected so that
 * rule is testable without waiting for midnight.
 */
@Service
class PuzzleStatsService(
    private val statsRepository: PuzzleStatsRepository,
    private val clock: Clock,
    private val eventPublisher: ApplicationEventPublisher,
) {
    fun findOrNull(userId: Long): PuzzleStats? = statsRepository.findByUserId(userId)

    /** Whether the user still has today's free puzzle available. */
    fun isFreeAvailable(userId: Long): Boolean = statsRepository.findByUserId(userId)?.lastFreeOn != LocalDate.now(clock)

    @Transactional
    fun markFreeTaken(user: User) {
        val row = load(user)

        statsRepository.save(row.copy(lastFreeOn = LocalDate.now(clock)))
    }

    /** Folds one finished attempt into the totals and the streak. */
    @Transactional
    fun recordAttempt(
        user: User,
        isSolved: Boolean,
    ) {
        val row = load(user)
        val solvedAt = clock.instant()
        val today = LocalDate.ofInstant(solvedAt, clock.zone)

        if (!isSolved) {
            statsRepository.save(row.copy(failedCount = row.failedCount + 1))

            return
        }

        val streak = nextStreak(row, today)

        // Read before the save, never after (EG-614): `row` is the managed
        // entity, and saving a copy of it merges the copy's `lastSolvedOn =
        // today` straight back onto it. Read afterwards, every solve by a
        // player who already had a stats row looked like the day's second.
        val isFirstToday = row.lastSolvedOn != today

        statsRepository.save(
            row.copy(
                solvedCount = row.solvedCount + 1,
                dayStreak = streak,
                bestStreak = maxOf(row.bestStreak, streak),
                lastSolvedOn = today,
            ),
        )

        // Carries the streak *after* folding this solve in, so a listener never
        // has to guess whether the number it sees includes what just happened.
        eventPublisher.publishEvent(
            PuzzleSolvedEvent(
                userId = user.id!!,
                dayStreak = streak,
                isFirstToday = isFirstToday,
                // The same instant `today` was read from, so a solve at 23:59
                // is that day's for the streak and for a sponsor's mission alike.
                occurredAt = solvedAt.toEpochMilli(),
            ),
        )
    }

    /** Folds one settled paid session into the money totals. */
    @Transactional
    fun recordPaidSession(
        user: User,
        net: BigDecimal,
        isWon: Boolean,
    ) {
        val row = load(user)

        statsRepository.save(
            row.copy(
                paidSessions = row.paidSessions + 1,
                paidSessionsWon = row.paidSessionsWon + if (isWon) 1 else 0,
                netEarned = row.netEarned.add(net),
            ),
        )
    }

    /**
     * The streak the user is on after solving today. A same-day solve leaves it
     * alone; yesterday extends it; anything older starts again at one.
     */
    private fun nextStreak(
        row: PuzzleStats,
        today: LocalDate,
    ): Int =
        when (row.lastSolvedOn) {
            today -> row.dayStreak.coerceAtLeast(1)
            today.minusDays(1) -> row.dayStreak + 1
            else -> 1
        }

    private fun load(user: User): PuzzleStats = user.id?.let { statsRepository.findByUserId(it) } ?: PuzzleStats(user = user)
}
