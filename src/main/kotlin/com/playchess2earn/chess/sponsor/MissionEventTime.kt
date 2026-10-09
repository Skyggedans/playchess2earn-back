package com.playchess2earn.chess.sponsor

import org.slf4j.Logger
import java.time.Clock
import java.time.Instant

/**
 * When the event behind a [MissionSignal] happened.
 *
 * The publisher stamps it, and a per-day mission's period is keyed by it rather
 * than by the delivery: Modulith can deliver a publication again minutes later
 * (EG-510), and keyed by a delivery after UTC midnight one afternoon's play
 * would open, and pay, a second day's claim (EG-545).
 *
 * A publication stored before the events carried the stamp has none. Its
 * delivery is all that is known about it, and what every such publication was
 * keyed by until then; the WARN is how anybody finds out one arrived.
 */
internal fun missionEventTime(
    epochMillis: Long?,
    event: Any,
    clock: Clock,
    log: Logger,
): Instant {
    if (epochMillis != null) return Instant.ofEpochMilli(epochMillis)

    log.warn("{} carries no occurredAt, so it was stored before EG-545; counting it at its delivery", event)

    return clock.instant()
}
