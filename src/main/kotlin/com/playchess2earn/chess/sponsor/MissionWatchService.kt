package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.spectator.SpectatorPresenceService
import com.playchess2earn.chess.tournament.TournamentQueryService
import org.slf4j.LoggerFactory
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.LocalDate
import java.util.concurrent.TimeUnit

/**
 * Minutes spent watching an event's live boards, by sampling.
 *
 * ### Why sampling and not durations
 *
 * The platform knows who is watching *now* — a Redis hash of current
 * subscriptions — and it has no honest moment when somebody stopped. A node
 * that dies without a DISCONNECT leaves its viewers on the books until the
 * other replicas notice, 30–45 s later, and prune them (EG-504); until then
 * `SpectatorPresenceService` still lists them. Subtracting a join from a leave
 * would therefore over-credit every time a process dies. A tick that credits
 * whoever is present over-credits by at most one tick, and only to people who
 * really were there until the crash.
 *
 * The slice credited must equal the tick interval or the numbers stop meaning
 * minutes; both come from [SponsorProperties] so they cannot drift apart in one
 * place and not the other.
 *
 * ### Be honest about what it pays for
 *
 * This pays for having the boards open. Nothing here can tell watching from
 * leaving a tab up, and pretending otherwise would be worse than the daily cap
 * that exists precisely because it cannot. The cap and the eligibility floor
 * are the whole defence; the copy on the card says what is measured.
 *
 * ### Two counters, both in Redis
 *
 * A running total per (event, player), which is what a mission's progress is
 * read from — absolute, so a replayed tick changes nothing — and a per-day
 * counter that the cap is enforced against. Neither is durable and neither
 * needs to be: they exist to move a claim along, and the claim is the record.
 */
@Service
class MissionWatchService(
    private val missionRepository: SponsorMissionRepository,
    private val missionService: MissionService,
    private val spectatorPresenceService: SpectatorPresenceService,
    private val tournamentQueryService: TournamentQueryService,
    private val redisTemplate: RedisTemplate<String, Any>,
    private val properties: SponsorProperties,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * One sample: credit everybody watching an event that is paying for it.
     *
     * Safe to skip — a missed tick is a minute nobody was credited, which is
     * the correct failure for a sampler. Safe to run twice only in the sense
     * that the *mission* is idempotent: the counters here would double-count,
     * which is why the schedule around this is locked cluster-wide.
     */
    fun sample() {
        val missions = missionRepository
            .findAllByTemplateAndStatus(MissionTemplate.WATCH_MINUTES, SponsorMissionStatus.ACTIVE)
            .filter { it.tournamentId != null }

        if (missions.isEmpty()) return

        val today = LocalDate.now(clock)
        val slice = properties.watchTickMinutes.coerceAtLeast(1)

        // One pass per event, not per mission: two brands paying for the same
        // arena must not credit the same minute twice.
        missions.map { it.tournamentId!! }.toSet().forEach { tournamentId ->
            runCatching { sampleEvent(tournamentId, today, slice) }
                .onFailure { log.warn("Watch sampling failed for {}: {}", tournamentId, it.message) }
        }
    }

    private fun sampleEvent(tournamentId: String, today: LocalDate, slice: Int) {
        val gameIds = tournamentQueryService.liveGameIds(tournamentId)

        if (gameIds.isEmpty()) return

        // Distinct across every board of the event and across a person's tabs:
        // watching two games at once is still one minute of one person's time.
        spectatorPresenceService.watchersOf(gameIds).forEach { userId ->
            val daily = dailyKey(tournamentId, userId, today)
            val already = (redisTemplate.opsForValue().get(daily) as? Number)?.toInt() ?: 0

            if (already >= properties.watchDailyCapMinutes) return@forEach

            redisTemplate.opsForValue().increment(daily, slice.toLong())
            redisTemplate.expire(daily, DAILY_TTL_HOURS, TimeUnit.HOURS)

            val total = redisTemplate.opsForValue().increment(totalKey(tournamentId, userId), slice.toLong())

            redisTemplate.expire(totalKey(tournamentId, userId), TOTAL_TTL_DAYS, TimeUnit.DAYS)

            missionService.record(
                MissionSignal(
                    kind = MissionSignalKind.SPECTATE_MINUTES,
                    userId = userId,
                    tournamentId = tournamentId,
                    // Absolute, never a delta — see MissionSignal.
                    value = total?.toInt() ?: slice,
                    occurredAt = clock.instant(),
                ),
            )
        }
    }

    private fun dailyKey(tournamentId: String, userId: Long, day: LocalDate) =
        "$DAILY_PREFIX$day:$tournamentId:$userId"

    private fun totalKey(tournamentId: String, userId: Long) = "$TOTAL_PREFIX$tournamentId:$userId"

    private companion object {
        const val DAILY_PREFIX = "watch:day:"
        const val TOTAL_PREFIX = "watch:total:"

        /** Long enough for a day to finish, short enough not to accumulate. */
        const val DAILY_TTL_HOURS = 48L

        /** Longer than any arena, shorter than forever. */
        const val TOTAL_TTL_DAYS = 7L
    }
}
