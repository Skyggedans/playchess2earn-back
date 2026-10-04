package com.playchess2earn.chess.game

import com.playchess2earn.chess.shared.maintenance.MaintenanceStatePort
import org.springframework.stereotype.Component
import java.time.Instant

/**
 * How long, from [fromMs] to [toMs], no clock in a game ran: the time the
 * maintenance wall was up, and the resume grace after it (EG-505). Nobody can
 * move behind the wall, so every clock, grace window and first-move deadline
 * leaves this out -- read from the recorded windows, never from the per-JVM
 * cache, so every replica settles on the same figure.
 */
internal fun MaintenanceStatePort.frozenMs(
    fromMs: Long,
    toMs: Long,
): Long =
    if (toMs <= fromMs) {
        0L
    } else {
        downtimeBetween(Instant.ofEpochMilli(fromMs), Instant.ofEpochMilli(toMs)).toMillis()
    }

/**
 * [frozenMs] for the frame mapper. MapStruct owns the mapper's constructor, so
 * it takes collaborators by field injection, and a bean of another module may
 * not be field-injected -- the same reason [GameFrameSettings] exists.
 */
@Component
class MaintenanceDowntime(
    private val maintenanceState: MaintenanceStatePort,
) {
    fun frozenMs(
        fromMs: Long,
        toMs: Long,
    ): Long = maintenanceState.frozenMs(fromMs, toMs)
}
