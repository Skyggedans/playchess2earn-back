package com.playchess2earn.chess.tournament

import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.game.GameSide
import com.playchess2earn.chess.game.GameStatus
import com.playchess2earn.chess.shared.config.SchedulingConfig
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Duration
import java.time.Instant

/**
 * The clocks the arena runs on.
 *
 * Three jobs with deliberately different shapes, following the two documented
 * in `PuzzleSchedule`:
 *
 * - the **pairing tick** runs on every node with no scheduler lock. A one-second
 *   clock that skips a beat because another node held the lock leaves players
 *   sitting idle, which is worse than a duplicate attempt — and the duplicate is
 *   a no-op, because the tick takes the arena's database lock and steps aside
 *   when another node holds it. The Redis claim in [TournamentGuard] only
 *   spares the database most of those attempts.
 * - the **lifecycle tick** has the same shape at a slower rate: starting and
 *   finishing are cheap and idempotent, and a missed beat delays an event.
 * - the **stale sweep** is rare and cluster-wide, so it takes a `@SchedulerLock`.
 *   It is the safety net under the fail-soft result adapter: a game that ended
 *   while the arena was not listening is reconciled here rather than leaving a
 *   board open forever and a prize pool unpaid.
 */
@Component
class TournamentSchedule(
    private val arenaService: TournamentArenaService,
    private val lifecycleService: TournamentLifecycleService,
    private val resultService: TournamentResultService,
    private val tournamentRepository: TournamentRepository,
    private val pairingRepository: TournamentPairingRepository,
    private val gameRepository: GameRepository,
    private val guard: TournamentGuard,
) {
    @Scheduled(fixedRate = PAIRING_TICK_MS, scheduler = SchedulingConfig.REALTIME_SCHEDULER)
    fun tickArena() {
        val now = Instant.now()

        guard.dueTicks(now).forEach { tournamentId ->
            if (!guard.claimTick(tournamentId)) return@forEach

            runCatching {
                arenaService.tick(tournamentId)
                // Re-arm rather than clearing: an arena with nobody free right
                // now will have somebody free a second from now.
                guard.scheduleTick(tournamentId, now.plusMillis(PAIRING_TICK_MS))
            }.onFailure {
                log.warn("Failed to tick tournament {}: {}", tournamentId, it.message)
            }
        }
    }

    @Scheduled(fixedRate = LIFECYCLE_TICK_MS, scheduler = SchedulingConfig.REALTIME_SCHEDULER)
    fun tickLifecycle() {
        val now = Instant.now()

        guard.dueLifecycles(now).forEach { tournamentId ->
            runCatching {
                lifecycleService.start(tournamentId)
                lifecycleService.finish(tournamentId)
            }.onFailure {
                log.warn("Failed to advance tournament {}: {}", tournamentId, it.message)
            }
        }
    }

    /**
     * The "starts soon" reminder.
     *
     * Cluster-locked, unlike the two ticks above: those are idempotent and a
     * duplicate is a no-op, while this one sends. A minute of granularity is
     * fine for a ten-minute warning, and the query is a single indexed range
     * over SCHEDULED rows.
     *
     * Stamping `startingNotifiedAt` is what makes it once-per-tournament — the
     * lock only stops two nodes racing, not the same node retrying after a
     * failure downstream of the send.
     */
    @Scheduled(fixedDelayString = "\${tournament.starting-reminder.rate-ms:60000}")
    @SchedulerLock(
        name = "tournamentStartingReminder",
        lockAtLeastFor = "#{@lockWindows.atLeast('\${tournament.starting-reminder.rate-ms:60000}')}",
        lockAtMostFor = "#{@lockWindows.atMost('\${tournament.starting-reminder.rate-ms:60000}', 'PT5M')}",
    )
    fun tickStartingSoon() {
        val now = Instant.now()

        tournamentRepository
            .findAllByStatusAndStartsAtBetweenAndStartingNotifiedAtIsNull(
                TournamentStatus.SCHEDULED,
                now,
                now.plus(STARTING_REMINDER_LEAD),
            ).forEach { tournament ->
                runCatching { lifecycleService.remindStartingSoon(tournament, now) }
                    .onFailure {
                        log.warn("Failed to remind for tournament {}: {}", tournament.id, it.message)
                    }
            }
    }

    /**
     * Catches what the ticks cannot: a tournament whose clocks were never
     * registered (created before this node booted, or Redis was flushed), and a
     * pairing whose game is terminal but whose result never landed.
     */
    @Scheduled(fixedDelayString = "\${tournament.sweep.rate-ms:300000}")
    @SchedulerLock(
        name = "tournamentStaleSweep",
        lockAtLeastFor = "#{@lockWindows.atLeast('\${tournament.sweep.rate-ms:300000}')}",
        lockAtMostFor = "#{@lockWindows.atMost('\${tournament.sweep.rate-ms:300000}', 'PT5M')}",
    )
    fun sweepStale() {
        val now = Instant.now()

        adoptOrphans(now)
        reconcileFinishedBoards()
    }

    /** Re-arms the clocks for anything live that is not in the ZSETs. */
    private fun adoptOrphans(now: Instant) {
        tournamentRepository
            .findAllByStatusIn(LIVE_STATUSES)
            .forEach { tournament ->
                runCatching {
                    if (tournament.status == TournamentStatus.SCHEDULED) {
                        guard.scheduleLifecycle(tournament.id, tournament.startsAt)
                    } else {
                        guard.scheduleTick(tournament.id, now)
                        guard.scheduleLifecycle(tournament.id, now)
                    }
                }.onFailure {
                    log.warn("Failed to adopt tournament {}: {}", tournament.id, it.message)
                }
            }
    }

    /**
     * Scores boards whose game finished without the arena hearing about it.
     *
     * The result port is fail-soft by design — a tournament bug must not break
     * a game's own finish path — so this is where a swallowed failure is picked
     * back up.
     */
    private fun reconcileFinishedBoards() {
        tournamentRepository
            .findAllByStatusIn(RUNNING_STATUSES)
            .flatMap { pairingRepository.findAllByTournamentIdAndFinishedAtIsNull(it.id) }
            .forEach { pairing ->
                val game = gameRepository.findById(pairing.gameId).orElse(null) ?: return@forEach

                if (game.status.isInProgress) return@forEach

                runCatching {
                    resultService.record(
                        gameId = pairing.gameId,
                        winnerUserId = winnerOf(game.status, game.winnerSide, pairing),
                        isVoid = game.status !in GameStatus.FINISHED,
                    )
                }.onFailure {
                    log.warn("Failed to reconcile tournament board {}: {}", pairing.gameId, it.message)
                }
            }
    }

    private fun winnerOf(
        status: GameStatus,
        winnerSide: GameSide?,
        pairing: TournamentPairing,
    ): Long? {
        if (status !in GameStatus.FINISHED) return null

        return when (winnerSide) {
            GameSide.WHITE -> pairing.whiteUserId
            GameSide.BLACK -> pairing.blackUserId
            else -> null
        }
    }

    private companion object {
        val log = LoggerFactory.getLogger(TournamentSchedule::class.java)

        const val PAIRING_TICK_MS = 1000L
        const val LIFECYCLE_TICK_MS = 5000L

        /** How far ahead the "starts soon" reminder looks (mockup: 10 minutes). */
        val STARTING_REMINDER_LEAD: Duration = Duration.ofMinutes(10)

        /** Anything the clocks still owe something to. */
        val LIVE_STATUSES =
            listOf(
                TournamentStatus.SCHEDULED,
                TournamentStatus.RUNNING,
                TournamentStatus.FINISHING,
            )

        /** Anything that can still have a board open. */
        val RUNNING_STATUSES =
            listOf(TournamentStatus.RUNNING, TournamentStatus.FINISHING)
    }
}
