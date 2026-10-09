package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.shared.event.TournamentCompletedEvent
import org.slf4j.LoggerFactory
import org.springframework.modulith.events.ApplicationModuleListener
import org.springframework.stereotype.Component
import java.time.Clock

/**
 * Turns "this arena is over" into progress on the presence missions.
 *
 * **No `@Transactional` here.** `@ApplicationModuleListener` already implies
 * `REQUIRES_NEW`, and a second one stops the application context from starting
 * — `ModuleListenerAnnotationTest` fails the build rather than letting that
 * reach a deploy. `MissionService.record` opens its own.
 *
 * Replay-safe by construction rather than by a de-duplication table: the
 * counters it hands over are absolute, and progress is written as a maximum.
 * The same event delivered three times leaves one claim and one payment, and
 * because each signal carries when the event completed rather than when it
 * arrived, so does a delivery after midnight — see [missionEventTime].
 *
 * Note what it does **not** read. The event carries who finished and how many
 * games they played, and nothing about how well — so a mission that rewarded
 * winning could not be written here even if a template for it existed.
 */
@Component
class MissionTournamentListener(
    private val missionService: MissionService,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @ApplicationModuleListener
    fun onTournamentCompleted(event: TournamentCompletedEvent) {
        val completedAt = missionEventTime(event.occurredAt, event, clock, log)

        event.finishers.forEach { (userId, gamesPlayed) ->
            // One signal, read differently by each template: finishing is a
            // yes-or-no, playing N games is the count.
            missionService.record(
                MissionSignal(
                    kind = MissionSignalKind.TOURNAMENT_FINISHED,
                    userId = userId,
                    tournamentId = event.tournamentId,
                    value = gamesPlayed,
                    occurredAt = completedAt,
                ),
            )
        }
    }
}
