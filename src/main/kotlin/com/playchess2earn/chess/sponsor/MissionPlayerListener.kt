package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.shared.event.PuzzleSolvedEvent
import com.playchess2earn.chess.shared.event.ReferralActivatedEvent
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
 * maximum on top of that, so a redelivery changes nothing.
 */
@Component
class MissionPlayerListener(
    private val missionService: MissionService,
    private val clock: Clock,
) {
    @ApplicationModuleListener
    fun onPuzzleSolved(event: PuzzleSolvedEvent) {
        // Two missions, two readings of one solve: today's puzzle is a
        // yes-or-no, the streak is the run of days it now stands at.
        if (event.isFirstToday) {
            missionService.record(
                MissionSignal(
                    kind = MissionSignalKind.PUZZLE_SOLVED,
                    userId = event.userId,
                    value = 1,
                    occurredAt = clock.instant(),
                ),
            )
        }

        missionService.record(
            MissionSignal(
                kind = MissionSignalKind.PUZZLE_STREAK,
                userId = event.userId,
                value = event.dayStreak,
                occurredAt = clock.instant(),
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
                occurredAt = clock.instant(),
            ),
        )
    }
}
