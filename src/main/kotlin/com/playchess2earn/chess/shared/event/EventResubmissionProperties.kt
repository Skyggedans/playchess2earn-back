package com.playchess2earn.chess.shared.event

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/** Resubmitting incomplete event publications (EG-510). */
@ConfigurationProperties(prefix = "events.resubmission")
data class EventResubmissionProperties(
    /** How often one replica, under a cluster-wide lock, looks for them. */
    val rate: Duration = Duration.ofMinutes(1),
    /**
     * How old a publication, or its last resubmission, must be before it is
     * resubmitted: well past the longest a listener runs, so what a replica
     * is still running is never run again beside it.
     */
    val olderThan: Duration = Duration.ofMinutes(5),
    /**
     * Publications resubmitted per pass, at most, and never more than the
     * async pool has room for: the listeners run there, next to live work.
     */
    val batch: Int = 20,
    /** Failed resubmissions after which a publication is left dead (the owner's decision, 2026-10-09). */
    val maxAttempts: Int = 5,
)
