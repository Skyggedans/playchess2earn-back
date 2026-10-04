package com.playchess2earn.chess.shared.maintenance

import java.time.Duration
import java.time.Instant


/** A maintenance window as the rest of the application needs to see it. */
data class MaintenanceWindowSnapshot(
    val startedAt: Instant,
    /** When it is expected to end. Null when nothing was promised. */
    val endsAt: Instant?,
    val note: String?,
)

/**
 * The maintenance wall's runtime state — raised and lowered without a restart,
 * and remembered afterwards.
 *
 * Declared here, implemented in the `maintenance` module, for the reason spelled
 * out on [com.playchess2earn.chess.shared.responsible.ResponsiblePlayPort]: the
 * consumers are `shared.web` (the status endpoint), [MaintenancePolicy] (the
 * wall) and `game` (which must not blame a player for an outage), and none of
 * them should grow an edge to a module whose only job is to be called by them.
 * The module exists at all only because this is the one part of maintenance that
 * owns a table — exactly why `geo` is a module while `shared.geo` holds its policy.
 */
interface MaintenanceStatePort {
    /** The window in force right now, or null when the platform is up. */
    fun current(): MaintenanceWindowSnapshot?

    /**
     * Whether the platform was down at any point between [from] and [to].
     *
     * Asked by the stale-game sweep: a game that went 24 hours without a move
     * because nobody could reach the server is not a player walking away, and
     * must not be scored as one.
     */
    fun wasDownBetween(from: Instant, to: Instant): Boolean

    /**
     * How long the platform was down between [from] and [to]: the time no game
     * clock runs (EG-505).
     *
     * A recorded window counts from when it was raised until
     * [MaintenanceProperties.resumeGrace] after it was lowered -- the time the
     * players need to find their way back to the board. One still open counts
     * up to [to]. Read from the windows themselves, never from the cache behind
     * [current]: whether a clock has run out must not depend on which replica
     * asks, nor on whether it has noticed the wall yet.
     */
    fun downtimeBetween(
        from: Instant,
        to: Instant,
    ): Duration
}
