package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.shared.event.PuzzleSolvedEvent
import com.playchess2earn.chess.shared.event.ReferralActivatedEvent
import org.slf4j.LoggerFactory
import org.springframework.modulith.events.ApplicationModuleListener
import org.springframework.stereotype.Component
import java.time.Clock

/**
 * The campaign-wide signals: puzzles solved and friends brought.
 *
 * Separate from [MissionTournamentListener] because these carry no tournament
 * at all — a puzzle solved during no event still counts, and a friend's first
 * staked game has nothing to do with an arena.
 *
 * **No `@Transactional`.** `@ApplicationModuleListener` already implies
 * `REQUIRES_NEW`, and a second one stops the application context from starting.
 *
 * Both events are already once-per-thing at their source, and progress is a
 * maximum on top of that, so a redelivery changes nothing. Each signal carries
 * when the event happened, not when it arrived, so a redelivery after midnight
 * changes nothing either — see [missionEventTime].
 */
@Component
class MissionPlayerListener(
    private val missionService: MissionService,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @ApplicationModuleListener
    fun onPuzzleSolved(event: PuzzleSolvedEvent) {
        val solvedAt = missionEventTime(event.occurredAt, event, clock, log)

        // Two missions, two readings of one solve: today's puzzle is a
        // yes-or-no, the streak is the run of days it now stands at.
        if (event.isFirstToday) {
            missionService.record(
                MissionSignal(
                    kind = MissionSignalKind.PUZZLE_SOLVED,
                    userId = event.userId,
                    value = 1,
                    occurredAt = solvedAt,
                ),
            )
        }

        missionService.record(
            MissionSignal(
                kind = MissionSignalKind.PUZZLE_STREAK,
                userId = event.userId,
                value = event.dayStreak,
                occurredAt = solvedAt,
            ),
        )
    }

    @ApplicationModuleListener
    fun onReferralActivated(event: ReferralActivatedEvent) {
        // Pays the referrer, and on top of the platform's own bonus rather than
        // instead of it.
        missionService.record(
            MissionSignal(
                kind = MissionSignalKind.REFERRAL_ACTIVATED,
                userId = event.referrerUserId,
                value = 1,
                occurredAt = missionEventTime(event.occurredAt, event, clock, log),
            ),
        )
    }
}
