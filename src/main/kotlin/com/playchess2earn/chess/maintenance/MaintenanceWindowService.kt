package com.playchess2earn.chess.maintenance

import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant


/** Raising and lowering the wall, and remembering that it happened. */
@Service
class MaintenanceWindowService(
    private val maintenanceWindowRepository: MaintenanceWindowRepository,
) {
    private val log = LoggerFactory.getLogger(MaintenanceWindowService::class.java)

    fun current(): MaintenanceWindow? =
        maintenanceWindowRepository.findFirstByEndedAtIsNullOrderByStartedAtDesc()

    fun wasDownBetween(from: Instant, to: Instant): Boolean =
        maintenanceWindowRepository.existsOverlapping(from, to)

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
