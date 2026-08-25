package com.playchess2earn.chess.shared.maintenance

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Instant


/**
 * The platform-wide maintenance switch and what the wall is allowed to promise.
 *
 * [enabled] defaults to `false` for the same reason [com.playchess2earn.chess.shared.geo.GeoProperties.enabled]
 * does: a deployment that has not decided to go down must not start refusing
 * people because a default said so.
 *
 * Bound at startup like every other flag in this application, so turning
 * maintenance on **takes a restart**. That is deliberate for now — a second,
 * restart-free configuration path (Redis is already wired) would mean two ways
 * to answer the same question, and the answer has to be unambiguous precisely
 * when the platform is down.
 */
@ConfigurationProperties(prefix = "maintenance")
data class MaintenanceProperties(
    val enabled: Boolean = false,

    /**
     * When the platform expects to be back. Drives the "about N minutes" line;
     * null means the wall shows no estimate rather than inventing one.
     */
    val backAt: Instant? = null,

    /** Optional one-line reason shown under the heading. Blank counts as absent. */
    val note: String? = null,
)
