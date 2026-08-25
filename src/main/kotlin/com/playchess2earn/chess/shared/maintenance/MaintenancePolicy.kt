package com.playchess2earn.chess.shared.maintenance

import org.springframework.stereotype.Component
import java.time.Duration
import java.time.Instant


/**
 * What the maintenance wall says right now.
 *
 * [etaMinutes] is null when nothing was promised and `0` once the promised
 * moment has passed while the switch is still on — "any moment now" rather than
 * a negative countdown, which is the one number a wall must never show.
 *
 * Named for what it is — the announcement made to visitors — to keep it distinct
 * from [com.playchess2earn.chess.maintenance.MaintenanceWindow], which is the
 * recorded fact that the platform was down.
 */
data class MaintenanceAnnouncement(
    val enabled: Boolean,
    val backAt: Instant?,
    val etaMinutes: Int?,
    val note: String?,
)

/**
 * Decides whether the wall is up, and what it promises.
 *
 * Two sources, and the config one wins. [MaintenanceProperties.enabled] is set
 * at deploy time and needs no database, which is exactly what you want when the
 * database is the thing being worked on. A [MaintenanceStatePort] window is the
 * ordinary case: raised and lowered at runtime, and — unlike the flag —
 * remembered afterwards, so the stale-game sweep can tell later that an outage
 * was ours and not a player's.
 */
@Component
class MaintenancePolicy(
    private val properties: MaintenanceProperties,
    private val state: MaintenanceStatePort,
) {
    fun isUnderMaintenance(): Boolean = properties.enabled || state.current() != null

    fun announcement(now: Instant): MaintenanceAnnouncement {
        // Config first: it is the deliberate, deploy-time decision, and it holds
        // even if the window table cannot be read.
        if (properties.enabled) {
            return announce(now, properties.backAt, properties.note)
        }

        val window = state.current()
            ?: return MaintenanceAnnouncement(
                enabled = false,
                backAt = null,
                etaMinutes = null,
                note = null,
            )

        return announce(now, window.endsAt, window.note)
    }

    private fun announce(now: Instant, backAt: Instant?, note: String?) =
        MaintenanceAnnouncement(
            enabled = true,
            backAt = backAt,
            etaMinutes = backAt?.let { minutesUntil(now, it) },
            note = note?.takeIf { it.isNotBlank() },
        )

    /** Rounded up: 30 seconds left reads as "about 1 minute", never "about 0". */
    private fun minutesUntil(now: Instant, target: Instant): Int {
        val seconds = Duration.between(now, target).seconds

        if (seconds <= 0) return 0

        return ((seconds + SECONDS_PER_MINUTE - 1) / SECONDS_PER_MINUTE).toInt()
    }

    private companion object {
        const val SECONDS_PER_MINUTE = 60L
    }
}
