package com.playchess2earn.chess.shared.event

import com.playchess2earn.chess.shared.config.room
import com.playchess2earn.chess.shared.web.StompPushes
import io.micrometer.core.instrument.Counter
import io.micrometer.core.instrument.MeterRegistry
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock
import org.slf4j.LoggerFactory
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.modulith.events.EventPublication
import org.springframework.modulith.events.IncompleteEventPublications
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * Resubmits the event publications a listener left incomplete (EG-510).
 *
 * Modulith's own replay (`republish-outstanding-events-on-restart`, off in
 * application.yml) ran at every boot while the context was still being
 * refreshed. It took every incomplete row whatever its age -- in a rolling
 * deploy, the events the other replica was running, which then ran twice --,
 * it ran before the STOMP relay was up, so a replayed push was lost and its
 * publication marked done, and it retried a row that always fails at every
 * boot, for good.
 *
 * Here, every [EventResubmissionProperties.rate], on one replica at a time:
 * - only once the application is ready and while this replica's broker relay
 *   is up, so what a listener pushes reaches somebody;
 * - only publications older than [EventResubmissionProperties.olderThan], and
 *   none resubmitted within it either: well past the longest a listener runs,
 *   so what a replica is still running is left alone;
 * - at most a batch, oldest first, and never more than the pool its
 *   listener runs on has room for ([ListenerPools]): the listeners run there,
 *   next to live work, and a pool with no room refuses what it is handed --
 *   a game start or a LiveKit call on a pool of its own, the rest on the
 *   shared one (EG-525);
 * - never a push ([StompSendEvent], [StompSendToUserEvent]): a frame is worth
 *   something only when it is sent (EG-509), and one minutes old would show
 *   a table a board it has left. Its publication is deleted instead, with a
 *   WARN (the owner's decision, 2026-10-09);
 * - each resubmission claimed in [EventPublicationAttempts] first, by one
 *   statement, so passes that overlap (ShedLock does not promise one per
 *   period, EG-530) resubmit a publication once;
 * - after [EventResubmissionProperties.maxAttempts] resubmissions, a
 *   publication still incomplete a threshold later is dead (the owner's
 *   decision, 2026-10-09): never resubmitted again, one WARN and
 *   `pc2e_event_publication_dead_total{listener}`. Its row stays for an admin
 *   to read and delete ([AdminEventPublicationController]).
 *
 * A resubmission counts as an attempt whatever comes of it. A listener that
 * returns deletes its publication (`completion-mode: DELETE`), and the next
 * pass forgets its attempts; one still incomplete a threshold later failed,
 * hung, or was refused by the pool.
 *
 * What it cannot prevent: Modulith marks a publication complete after the
 * listener's own transaction has committed, in a transaction of its own, so a
 * replica that stops in between leaves a publication whose effects are done.
 * Its listener runs again here. The listeners whose second run would show
 * guard themselves, or EG-510 says why they need not.
 */
@Component
class EventPublicationResubmission(
    private val publications: IncompleteEventPublications,
    private val attempts: EventPublicationAttempts,
    private val pushes: StompPushes,
    /** Every async pool, by its bean name. */
    private val pools: Map<String, ThreadPoolTaskExecutor>,
    private val properties: EventResubmissionProperties,
    private val registry: MeterRegistry,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(EventPublicationResubmission::class.java)

    private val listenerPools = ListenerPools(SHARED_POOL)

    /** Not before the application is up: scheduled jobs start while the boot's own work still runs. */
    @Volatile
    private var ready = false

    @EventListener(ApplicationReadyEvent::class)
    fun onApplicationReady() {
        ready = true
    }

    @Scheduled(
        fixedRateString = "\${events.resubmission.rate:PT1M}",
        initialDelayString = "\${events.resubmission.rate:PT1M}",
    )
    @SchedulerLock(
        name = "eventPublicationResubmission",
        lockAtLeastFor = "#{@lockWindows.atLeast('\${events.resubmission.rate:PT1M}')}",
        lockAtMostFor = "#{@lockWindows.atMost('\${events.resubmission.rate:PT1M}', 'PT5M')}",
    )
    fun resubmit() {
        if (!ready || !pushes.isBrokerAvailable) {
            return
        }

        try {
            pass()
        } catch (e: Exception) {
            log.warn("Event publication resubmission pass failed: {}", e.message, e)
        }
    }

    private fun pass() {
        val now = clock.instant().truncatedTo(ChronoUnit.MICROS)
        val cutoff = now.minus(properties.olderThan)

        attempts.forgetFinished()
        attempts.markDead(now, cutoff, properties.maxAttempts).forEach(::reportDead)

        val batch = Batch(properties.batch, now, cutoff)

        publications.resubmitIncompletePublications(batch::take)

        if (batch.taken > 0) {
            log.info("Resubmitted {} event publication(s) older than {}", batch.taken, properties.olderThan)
        }

        if (batch.dropped > 0) {
            log.warn(
                "Dropped {} push publication(s) older than {} instead of resubmitting them: a frame is worth something only when it is sent",
                batch.dropped,
                properties.olderThan,
            )
        }
    }

    private fun reportDead(dead: DeadEventPublication) {
        val listener = shortName(dead.listenerId)

        Counter
            .builder(DEAD)
            .description("Event publications left incomplete after every resubmission they were allowed")
            .tag("listener", listener)
            .register(registry)
            .increment()

        log.warn(
            "Event publication {} to {} is still incomplete after {} resubmissions and will not be resubmitted again; " +
                "it stays for an admin (GET /admin/event-publications/dead)",
            dead.id,
            listener,
            dead.attempts,
        )
    }

    /**
     * One pass's share: Modulith asks about each incomplete publication in
     * turn, oldest first, and dispatches the ones this takes before it asks
     * about the next. A pool's room is read once, the first time a
     * publication for it comes up, and counted down as the pass hands it
     * work.
     */
    private inner class Batch(
        private var left: Int,
        private val now: Instant,
        private val cutoff: Instant,
    ) {
        private val roomLeft = mutableMapOf<String, Int>()

        var taken = 0
            private set

        var dropped = 0
            private set

        fun take(publication: EventPublication): Boolean {
            if (publication.publicationDate.isAfter(cutoff)) {
                return false
            }

            if (publication.event is StompSendEvent || publication.event is StompSendToUserEvent) {
                if (attempts.discard(publication.identifier)) {
                    dropped++
                }

                return false
            }

            if (left <= 0) {
                return false
            }

            val pool = listenerPools.of(publication)
            val free = roomLeft.getOrPut(pool) { (pools[pool] ?: pools.getValue(SHARED_POOL)).room() }

            if (free <= 0) {
                return false
            }

            if (attempts.claim(publication.identifier, now, cutoff, properties.maxAttempts) == null) {
                return false
            }

            roomLeft[pool] = free - 1
            left--
            taken++

            return true
        }
    }

    private companion object {
        const val DEAD = "pc2e.event.publication.dead"

        /** The pool the module listeners run on unless they name another. */
        const val SHARED_POOL = "asyncExecutor"

        /** `com.x.GameService.onLobbyGameReadyToStart(com.x.Event)` → `GameService.onLobbyGameReadyToStart`. */
        fun shortName(listenerId: String): String =
            listenerId
                .substringBefore('(')
                .split('.')
                .takeLast(2)
                .joinToString(".")
    }
}
