package com.playchess2earn.chess.puzzle

import com.playchess2earn.chess.shared.config.SchedulingConfig
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Instant
import java.util.Date

/**
 * Closes sessions nobody closed themselves.
 *
 * Two jobs with deliberately different shapes:
 *
 * - the deadline tick runs on **every** node with no scheduler lock. A one-second
 *   clock that skips a beat because another node held the lock is worse than a
 *   duplicate attempt, and the duplicate is already a no-op — [PuzzleGuard]
 *   claims each expiry in Redis. Same reasoning as the game timer.
 * - the stale sweep is rare and cluster-wide, so it takes a `@SchedulerLock`.
 *
 * Both always route through settlement, which refunds. A session that is over
 * but unsettled is escrow nobody owns — the exact gap `game`'s stale-abandon
 * path has, and the reason this ships alongside paid modes rather than after.
 */
@Component
class PuzzleSchedule(
    private val puzzleService: PuzzleService,
    private val sessionRepository: PuzzleSessionRepository,
    private val guard: PuzzleGuard,
    private val properties: PuzzleProperties,
) {
    @Scheduled(fixedRate = DEADLINE_TICK_MS, scheduler = SchedulingConfig.REALTIME_SCHEDULER)
    fun expireDeadlines() {
        val now = Instant.now()

        guard.expiredSessions(now).forEach { sessionId ->
            if (!guard.claimExpiry(sessionId)) return@forEach

            try {
                puzzleService.expire(sessionId)
            } catch (e: Exception) {
                // One bad session must not stop the tick for every other one.
                log.warn("Failed to expire puzzle session {}: {}", sessionId, e.message)
            }
        }
    }

    /**
     * Catches what the deadline tick cannot: a session whose clock never got
     * registered, or one waiting for a field that never filled.
     */
    @Scheduled(fixedDelayString = "\${puzzle.sweep.rate-ms:300000}")
    @SchedulerLock(
        name = "puzzleStaleSweep",
        lockAtLeastFor = "#{@lockWindows.atLeast('\${puzzle.sweep.rate-ms:300000}')}",
        lockAtMostFor = "#{@lockWindows.atMost('\${puzzle.sweep.rate-ms:300000}', 'PT5M')}",
    )
    fun sweepStale() {
        val matchTimeout =
            properties.modes.values
                .maxOfOrNull { it.matchTimeout.seconds }
                ?: DEFAULT_MATCH_TIMEOUT_SECONDS

        val cutoff = Date.from(Instant.now().minusSeconds(matchTimeout))

        sessionRepository
            .findByStatusAndCreatedAtBefore(PuzzleSessionStatus.MATCHING, cutoff)
            .forEach { session ->
                runCatching { puzzleService.abandon(session.id, PuzzleSessionStatus.CANCELED) }
                    .onFailure { log.warn("Failed to cancel stale puzzle session {}: {}", session.id, it.message) }
            }

        sessionRepository
            .findByStatusInAndDeadlineAtBefore(
                listOf(PuzzleSessionStatus.RUNNING, PuzzleSessionStatus.COUNTDOWN),
                Instant.now().minusSeconds(STALE_GRACE_SECONDS),
            ).forEach { session ->
                runCatching { puzzleService.expire(session.id) }
                    .onFailure { log.warn("Failed to expire stranded puzzle session {}: {}", session.id, it.message) }
            }
    }

    companion object {
        private val log = LoggerFactory.getLogger(PuzzleSchedule::class.java)

        private const val DEADLINE_TICK_MS = 1000L
        private const val DEFAULT_MATCH_TIMEOUT_SECONDS = 60L

        /** How far past its deadline a session must be before the sweep adopts it. */
        private const val STALE_GRACE_SECONDS = 60L
    }
}
