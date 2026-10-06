package com.playchess2earn.chess.shared.replica

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/**
 * How a replica tells the others it is alive, and how long presence written
 * before EG-504 is trusted.
 *
 * The defaults find a crashed replica within 30–45 s: the mark lapses 30 s
 * after the last refresh, and the sweep that prunes its sessions runs every
 * `presence.replica.sweep-every` (PT12S). The grace window of a player it
 * held starts then, not at the crash (owner decision, EG-504).
 */
@ConfigurationProperties(prefix = "presence.replica")
data class ReplicaProperties(
    /** How long a mark outlives its last refresh. Past it the replica is dead to the others. */
    val ttl: Duration = Duration.ofSeconds(30),
    /** How often a replica refreshes its own mark, on a thread of its own. */
    val refreshEvery: Duration = Duration.ofSeconds(10),
    /**
     * How long a member that names no replica, written by a version before
     * EG-504, counts as alive. Counted from the first start of a version that
     * names them.
     */
    val legacyGrace: Duration = Duration.ofHours(12),
    /**
     * How long a replica must have been up before it sweeps those members:
     * a replica of the version before may still be rolling out, and its live
     * sessions name no replica either.
     */
    val legacySweepUptime: Duration = Duration.ofMinutes(10),
)
