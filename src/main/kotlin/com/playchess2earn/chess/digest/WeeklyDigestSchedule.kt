package com.playchess2earn.chess.digest

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneOffset

/** What one run of the digest did, for its log line and its tests. */
data class WeeklyDigestRun(
    val sent: Int = 0,
    val skipped: Int = 0,
    val failed: Int = 0,
)

/**
 * Sends the weekly digest (EG-765), once cluster-wide via @SchedulerLock, on
 * Monday morning UTC by default.
 *
 * It reports the ISO week before the one it runs in, so a run held up past
 * Monday still reports the week that ended, and the per-player claim keeps a
 * second run from sending it again. Each player is their own transaction and
 * their own try/catch: one bad row costs that player their digest, never the
 * players after them.
 */
@Component
class WeeklyDigestSchedule(
    private val weeklyDigestService: WeeklyDigestService,
    private val properties: WeeklyDigestProperties,
    private val clock: Clock,
) {
    @Scheduled(cron = "\${digest.weekly.cron:0 0 8 * * MON}", zone = "\${digest.weekly.zone:UTC}")
    @SchedulerLock(name = "weeklyDigest", lockAtLeastFor = "PT5M", lockAtMostFor = "PT2H")
    fun send() {
        val _ = run()
    }

    fun run(): WeeklyDigestRun {
        if (!properties.enabled) return WeeklyDigestRun()

        val now = clock.instant()
        val week =
            LocalDate
                .ofInstant(now, ZoneOffset.UTC)
                .with(DayOfWeek.MONDAY)
                .minusWeeks(1)

        val recipients =
            runCatching { weeklyDigestService.recipientIds() }
                .onFailure { log.warn("Weekly digest for the week of {} could not read its recipients", week, it) }
                .getOrElse { return WeeklyDigestRun() }

        var sent = 0
        var skipped = 0
        var failed = 0

        recipients.forEach { userId ->
            try {
                when (weeklyDigestService.sendTo(userId, week, now)) {
                    WeeklyDigestOutcome.SENT -> sent++
                    else -> skipped++
                }
            } catch (e: Exception) {
                failed++
                log.warn("Weekly digest for the week of {} not sent to user {}", week, userId, e)
            }
        }

        log.info("Weekly digest for the week of {}: {} sent, {} skipped, {} failed", week, sent, skipped, failed)

        return WeeklyDigestRun(sent = sent, skipped = skipped, failed = failed)
    }

    private companion object {
        private val log = LoggerFactory.getLogger(WeeklyDigestSchedule::class.java)
    }
}
