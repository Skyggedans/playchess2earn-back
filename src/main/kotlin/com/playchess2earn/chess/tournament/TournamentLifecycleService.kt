package com.playchess2earn.chess.tournament

import com.playchess2earn.chess.shared.event.TournamentCompletedEvent
import com.playchess2earn.chess.shared.event.TournamentStartingEvent
import org.slf4j.LoggerFactory
import org.springframework.context.ApplicationEventPublisher
import org.springframework.context.annotation.Lazy
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Duration
import java.time.Instant

/**
 * Starts and ends tournaments.
 *
 * Every transition goes through [TournamentRepository.transition], a
 * conditional update that reports how many rows it touched. Zero means another
 * node got there first, which is the signal to stop rather than to retry — two
 * nodes must not both decide a tournament has started and both open its first
 * pairings.
 *
 * The end is two steps on purpose. At `ends_at` the arena stops pairing but the
 * boards already in flight keep playing: cutting a game short because the
 * tournament clock hit zero would void a result the players earned. Only once
 * the last board closes — or the finish grace runs out — does the tournament
 * complete and its money move.
 */
@Service
class TournamentLifecycleService(
    private val tournamentRepository: TournamentRepository,
    private val playerRepository: TournamentPlayerRepository,
    private val reminderRepository: TournamentReminderRepository,
    private val pairingRepository: TournamentPairingRepository,
    private val resultService: TournamentResultService,
    private val settlementService: TournamentSettlementService,
    private val guard: TournamentGuard,
    private val properties: TournamentProperties,
    private val eventPublisher: ApplicationEventPublisher,
    @param:Lazy private val queryService: TournamentQueryService,
) {
    /**
     * Tells everyone waiting on [tournament] that it starts shortly.
     *
     * The stamp is written first and in the same transaction as the read that
     * selected the tournament, so a failure anywhere after it costs one missed
     * reminder rather than a repeated one — for a seat someone already paid an
     * entry fee for, a duplicate nudge every minute until the tick succeeds is
     * the worse of the two.
     *
     * An audience that has emptied out since the tournament was scheduled
     * stamps and sends nothing; there is nobody to remind and the row should
     * not be reconsidered every minute until it starts.
     *
     * The audience is entrants plus anyone who asked to be reminded without
     * entering -- a watcher deciding whether to turn up. De-duplicated, because
     * an entrant may well have set a reminder before buying their seat.
     */
    @Transactional
    fun remindStartingSoon(
        tournament: Tournament,
        now: Instant,
    ) {
        val entrants = playerRepository.findAllByTournamentId(tournament.id)
        val audience = (entrants.mapNotNull { it.user.id } + reminderRepository.subscriberIds(tournament.id)).distinct()

        tournamentRepository.save(tournament.copy(startingNotifiedAt = now))

        if (audience.isEmpty()) return

        val minutes = Duration.between(now, tournament.startsAt).toMinutes().coerceAtLeast(0)

        eventPublisher.publishEvent(
            TournamentStartingEvent(
                userIds = audience,
                tournamentId = tournament.id,
                tournamentName = tournament.name,
                startsInMinutes = minutes,
                startsAt = tournament.startsAt.toEpochMilli(),
                prizeFund = TournamentPrizes.poolFor(tournament, entrants.size.toLong()),
            ),
        )
    }

    /**
     * Moves a scheduled tournament to RUNNING, or cancels it if too few people
     * turned up.
     *
     * Cancelling rather than running a two-person "arena" is the honest call
     * when the field never materialised, and it is what returns the entry fees.
     */
    @Transactional
    fun start(tournamentId: String) {
        val tournament = tournamentRepository.findById(tournamentId).orElse(null) ?: return

        if (tournament.status != TournamentStatus.SCHEDULED) return
        if (Instant.now().isBefore(tournament.startsAt)) return

        val registered = playerRepository.countByTournamentId(tournamentId)

        // A house arena waits for its players (EG-739): with few people about,
        // cancelling at the start cancels nearly every one of them. It runs
        // open to late entries instead, and is judged at its end.
        if (registered < tournament.minPlayers && !tournament.isHouseArena()) {
            cancelUnderfilled(tournament)

            return
        }

        if (tournamentRepository.transition(
                tournamentId,
                TournamentStatus.SCHEDULED,
                TournamentStatus.RUNNING,
            ) == 0
        ) {
            return
        }

        val pot = TournamentPrizes.poolFor(tournament, registered)

        tournamentRepository.save(
            tournament.copy(
                status = TournamentStatus.RUNNING,
                startedAt = Instant.now(),
                pot = pot,
            ),
        )

        guard.scheduleTick(tournamentId, Instant.now())
        guard.scheduleLifecycle(tournamentId, tournament.endsAt)

        // A status change is news to everyone with the page open, and until now
        // the topic only ever spoke when a result landed — so a tournament could
        // start under a page still saying it had not.
        queryService.publishSnapshot(tournamentId)
    }

    /**
     * Stops pairing at the clock, then completes once the boards are clear.
     *
     * Called repeatedly by the lifecycle tick, so it is written to be safe to
     * run at any point in either phase.
     *
     * Takes the arena lock first, as the pairing tick does: a tick that read
     * RUNNING must not still be seating players after this has moved the
     * tournament on. When a tick holds it, this steps aside rather than hold
     * a thread of the realtime scheduler; the tournament is still due on the
     * lifecycle clock, which comes round again in a few seconds.
     */
    @Transactional
    fun finish(tournamentId: String) {
        if (!tournamentRepository.tryLockArena(tournamentId)) return

        val tournament = tournamentRepository.findById(tournamentId).orElse(null) ?: return
        val now = Instant.now()

        if (tournament.status == TournamentStatus.RUNNING) {
            if (now.isBefore(tournament.endsAt)) return

            if (tournamentRepository.transition(
                    tournamentId,
                    TournamentStatus.RUNNING,
                    TournamentStatus.FINISHING,
                ) == 0
            ) {
                return
            }

            guard.clearTick(tournamentId)
            guard.scheduleLifecycle(tournamentId, now.plusSeconds(FINISHING_POLL_SECONDS))

            queryService.publishSnapshot(tournamentId)

            return
        }

        if (tournament.status != TournamentStatus.FINISHING) return

        val openBoards = pairingRepository.findAllByTournamentIdAndFinishedAtIsNull(tournamentId)
        val graceExpired = now.isAfter(tournament.endsAt.plus(properties.finishGrace))

        if (openBoards.isNotEmpty() && !graceExpired) {
            guard.scheduleLifecycle(tournamentId, now.plusSeconds(FINISHING_POLL_SECONDS))

            return
        }

        // Past the cap a board that never closed is scored VOID rather than
        // left open. One hung game must not hold a prize pool hostage.
        openBoards.forEach { pairing ->
            runCatching { resultService.record(pairing.gameId, winnerUserId = null, isVoid = true) }
                .onFailure { log.warn("Failed to void tournament pairing {}: {}", pairing.gameId, it.message) }
        }

        val players = playerRepository.findAllByTournamentId(tournamentId)

        // The other half of the house arena's rule: one nobody played a game in
        // was never an event, so it closes as cancelled and leaves the schedule
        // rather than standing there as a result with no results.
        if (tournament.isHouseArena() && players.none { it.gamesPlayed > 0 }) {
            closeUnplayed(tournament, now)

            return
        }

        if (tournamentRepository.transition(
                tournamentId,
                TournamentStatus.FINISHING,
                TournamentStatus.COMPLETED,
            ) == 0
        ) {
            return
        }

        tournamentRepository.save(
            tournament.copy(status = TournamentStatus.COMPLETED, finishedAt = now),
        )

        // Settled in the same transaction as the completion, so a tournament is
        // never left COMPLETED with escrow nobody owns — the exact gap that
        // stranded money in `game`'s stale-abandon path.
        settlementService.settle(tournamentId)

        // Announced after settlement, so anybody acting on "this is over" sees
        // a tournament whose money has already moved. Nobody's place or score
        // travels with it — see the event's own note.
        eventPublisher.publishEvent(
            TournamentCompletedEvent(
                tournamentId = tournamentId,
                finishers = players
                    .filter { it.status != TournamentPlayerStatus.WITHDRAWN && it.gamesPlayed > 0 }
                    .associate { it.user.id!! to it.gamesPlayed },
                occurredAt = now.toEpochMilli(),
            ),
        )

        guard.clearTick(tournamentId)
        guard.clearLifecycle(tournamentId)

        // Last frame of the event: the final table, with the places settlement
        // just wrote. Published after settle() so the standings it carries are
        // the paid ones.
        queryService.publishSnapshot(tournamentId)
    }

    /** Registers a newly created tournament with the clocks that will run it. */
    fun arm(tournament: Tournament) {
        guard.scheduleLifecycle(tournament.id, tournament.startsAt)
    }

    private fun closeUnplayed(
        tournament: Tournament,
        now: Instant,
    ) {
        if (tournamentRepository.transition(
                tournament.id,
                TournamentStatus.FINISHING,
                TournamentStatus.CANCELED,
            ) == 0
        ) {
            return
        }

        tournamentRepository.save(tournament.copy(status = TournamentStatus.CANCELED, canceledAt = now))

        settlementService.settle(tournament.id)

        guard.clearTick(tournament.id)
        guard.clearLifecycle(tournament.id)

        queryService.publishSnapshot(tournament.id)

        log.info("Closed house arena {} — no game was played in it", tournament.id)
    }

    /** The platform's own free arena, from the house schedule (EG-737). */
    private fun Tournament.isHouseArena(): Boolean =
        source == TournamentSource.PLATFORM && prizeModel == TournamentPrizeModel.FREE

    private fun cancelUnderfilled(tournament: Tournament) {
        if (tournamentRepository.transition(
                tournament.id,
                TournamentStatus.SCHEDULED,
                TournamentStatus.CANCELED,
            ) == 0
        ) {
            return
        }

        tournamentRepository.save(
            tournament.copy(status = TournamentStatus.CANCELED, canceledAt = Instant.now()),
        )

        settlementService.settle(tournament.id)

        guard.clearTick(tournament.id)
        guard.clearLifecycle(tournament.id)

        queryService.publishSnapshot(tournament.id)

        log.info(
            "Canceled tournament {} — fewer than {} players registered",
            tournament.id,
            tournament.minPlayers,
        )
    }

    private companion object {
        val log = LoggerFactory.getLogger(TournamentLifecycleService::class.java)

        /** How often the finishing phase re-checks whether the boards are clear. */
        const val FINISHING_POLL_SECONDS = 5L
    }
}
