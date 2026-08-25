package com.playchess2earn.chess.shared.maintenance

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
}
