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
 */
data class MaintenanceWindow(
    val enabled: Boolean,
    val backAt: Instant?,
    val etaMinutes: Int?,
    val note: String?,
)

/**
 * Turns [MaintenanceProperties] into the answer clients render.
 *
 * Takes `now` as a parameter instead of holding a `Clock`: the application
 * registers no `Clock` bean, and a pure function is what
 * [com.playchess2earn.chess.shared.geo.GeoPolicy] already is.
 */
@Component
class MaintenancePolicy(
    private val properties: MaintenanceProperties,
) {
    fun isUnderMaintenance(): Boolean = properties.enabled

    fun window(now: Instant): MaintenanceWindow =
        MaintenanceWindow(
            enabled = properties.enabled,
            backAt = properties.backAt,
            etaMinutes = properties.backAt?.let { minutesUntil(now, it) },
            note = properties.note?.takeIf { it.isNotBlank() },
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
