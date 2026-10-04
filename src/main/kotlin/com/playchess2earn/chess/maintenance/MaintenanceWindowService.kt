package com.playchess2earn.chess.maintenance

import com.playchess2earn.chess.shared.maintenance.MaintenanceProperties
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Duration
import java.time.Instant


/** Raising and lowering the wall, and remembering that it happened. */
@Service
class MaintenanceWindowService(
    private val maintenanceWindowRepository: MaintenanceWindowRepository,
    // Defaulted so the tests that build this by hand need not know about it;
    // Spring injects the bean, which is always there.
    private val properties: MaintenanceProperties = MaintenanceProperties(),
) {
    private val log = LoggerFactory.getLogger(MaintenanceWindowService::class.java)

    fun current(): MaintenanceWindow? =
        maintenanceWindowRepository.findFirstByEndedAtIsNullOrderByStartedAtDesc()

    fun wasDownBetween(from: Instant, to: Instant): Boolean =
        maintenanceWindowRepository.existsOverlapping(from, to)

    /**
     * How long the platform was down between [from] and [to] (EG-505): each
     * window from when it was raised until the resume grace after it was
     * lowered, one still open up to [to]. A wall raised again before the last
     * one's grace has run out continues the same stretch, which counts once.
     */
    fun downtimeBetween(
        from: Instant,
        to: Instant,
    ): Duration {
        if (!to.isAfter(from)) return Duration.ZERO

        val grace = properties.resumeGrace
        var total = Duration.ZERO
        // Everything before this is counted already, or outside the span.
        var counted = from

        for (window in maintenanceWindowRepository.findOverlapping(from.minus(grace), to)) {
            val start = maxOf(window.startedAt, counted)
            val end = minOf(window.endedAt?.plus(grace) ?: to, to)

            if (end.isAfter(start)) {
                total += Duration.between(start, end)
                counted = end
            }
        }

        return total
    }

    /**
     * Raises the wall, or updates the estimate on the one already up.
     *
     * Never opens a second window: two overlapping records would make
     * "was the platform down then?" ambiguous, and there is only one platform.
     */
    @IgnorableReturnValue
    @Transactional
    fun open(endsAt: Instant?, note: String?, openedBy: String?): MaintenanceWindow {
        val existing = current()

        if (existing != null) {
            log.info("Maintenance already in force since {} — updating its estimate", existing.startedAt)

            return maintenanceWindowRepository.save(
                MaintenanceWindow(
                    id = existing.id,
                    startedAt = existing.startedAt,
                    endsAt = endsAt,
                    note = note,
                    openedBy = existing.openedBy,
                ),
            )
        }

        log.warn("Maintenance wall raised by {} (until {})", openedBy ?: "unknown", endsAt)

        return maintenanceWindowRepository.save(
            MaintenanceWindow(
                startedAt = Instant.now(),
                endsAt = endsAt,
                note = note,
                openedBy = openedBy,
            ),
        )
    }

    /**
     * Lowers the wall. Idempotent — nothing open is already the desired state,
     * which matters because this is the call somebody makes in a hurry.
     */
    @IgnorableReturnValue
    @Transactional
    fun close(): MaintenanceWindow? {
        val existing = current() ?: return null

        log.warn("Maintenance wall lowered (raised at {})", existing.startedAt)

        return maintenanceWindowRepository.save(
            MaintenanceWindow(
                id = existing.id,
                startedAt = existing.startedAt,
                endsAt = existing.endsAt,
                endedAt = Instant.now(),
                note = existing.note,
                openedBy = existing.openedBy,
            ),
        )
    }
}
