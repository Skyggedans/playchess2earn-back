package com.playchess2earn.chess.maintenance

import com.playchess2earn.chess.shared.maintenance.MaintenanceStatePort
import com.playchess2earn.chess.shared.maintenance.MaintenanceWindowSnapshot
import org.springframework.stereotype.Component
import java.time.Duration
import java.time.Instant


/**
 * Answers [MaintenanceStatePort] from the window table.
 *
 * [current] is read on **every request** by the wall's interceptor, so it is
 * cached in-process for [ttlMillis] rather than hitting the database each time.
 * A few seconds of staleness is the right trade in both directions: raising the
 * wall a moment late costs nothing, and neither does lowering it a moment late,
 * whereas a query per request costs one on every request forever.
 *
 * Deliberately NOT the shared Redis cache: this runs while the platform is
 * broken, and the answer to "are we broken?" should depend on as little as
 * possible. A local field still works when Redis does not.
 *
 * Eviction is local, so a second replica notices a toggle within [ttlMillis]
 * rather than instantly. That is why the window is short.
 */
@Component
class MaintenanceStateAdapter(
    private val maintenanceWindowService: MaintenanceWindowService,
    private val ttlMillis: Long = DEFAULT_TTL_MILLIS,
) : MaintenanceStatePort {
    private data class Cached(val value: MaintenanceWindowSnapshot?, val atNanos: Long)

    @Volatile
    private var cached: Cached? = null

    override fun current(): MaintenanceWindowSnapshot? {
        val now = System.nanoTime()
        val hit = cached

        if (hit != null && now - hit.atNanos < ttlMillis * NANOS_PER_MILLI) return hit.value

        val fresh = maintenanceWindowService.current()?.let {
            MaintenanceWindowSnapshot(startedAt = it.startedAt, endsAt = it.endsAt, note = it.note)
        }

        cached = Cached(fresh, now)

        return fresh
    }

    /** Never cached: asked once per stale game by an hourly sweep, about the past. */
    override fun wasDownBetween(from: Instant, to: Instant): Boolean =
        maintenanceWindowService.wasDownBetween(from, to)

    /**
     * Never cached: it decides whether a game is lost on time, so every replica
     * must give the same answer from the moment a window is committed -- not up
     * to [ttlMillis] later.
     */
    override fun downtimeBetween(
        from: Instant,
        to: Instant,
    ): Duration = maintenanceWindowService.downtimeBetween(from, to)

    /** Drops the cache so a toggle on THIS instance takes effect at once. */
    fun invalidate() {
        cached = null
    }

    private companion object {
        const val DEFAULT_TTL_MILLIS = 5_000L
        const val NANOS_PER_MILLI = 1_000_000L
    }
}
