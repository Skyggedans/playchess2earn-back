package com.playchess2earn.chess.shared.geo

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/**
 * Which jurisdictions may play for money.
 *
 * Configuration rather than a database table, on purpose. The list is a legal
 * artefact: it should move through code review and land in git history alongside
 * the deploy that enacted it, not be mutable by whoever has a psql prompt with no
 * audit and no reviewer. It is also read on the stake path, where a `Set` lookup
 * beats a query. The cost is honest and already precedented by every other knob
 * in this file — changing it needs a restart.
 *
 * ## What this is NOT
 *
 * The country comes from `X-Forwarded-For`, which is client-supplied and which
 * Traefik appends to rather than overwrites. That makes this a good way to show
 * the right screen to an honest visitor, and a poor way to stop a determined one.
 * Treat it as a statement of where we operate, not as a tamper-proof control. If
 * a licence ever requires the latter, configure the proxy to overwrite
 * `X-Forwarded-For` with the real peer, or read a header only the proxy can set.
 */
@ConfigurationProperties("geo")
data class GeoProperties(
    val enabled: Boolean = false,
    val databasePath: String = "/app/geoip/GeoLite2-Country.mmdb",
    /** How often to check whether the sidecar has rewritten the database. */
    val reloadCheck: Duration = Duration.ofHours(1),
    /**
     * What an unresolvable country gets.
     *
     * Defaults to ALLOWED: a corrupt or missing database must not lock every
     * paying player out of a product that otherwise works. A deployment under an
     * actual licence flips this to FREE_PLAY_ONLY, which fails safe without
     * stranding anyone. The `geo.database.loaded` gauge is what makes either
     * choice operable — with fail-open, a missing file is otherwise invisible.
     */
    val onResolutionFailure: GeoDecision = GeoDecision.ALLOWED,
    /** ISO alpha-2 codes refused outright. */
    val blocked: Set<String> = emptySet(),
    /** ISO alpha-2 codes that may play, but never for money. */
    val freePlayOnly: Set<String> = emptySet(),
    /**
     * ISO alpha-2 codes explicitly permitted.
     *
     * Empty means denylist mode: everything not named in [blocked] or
     * [freePlayOnly] is allowed. Non-empty flips to allowlist mode: everything
     * not named here is blocked.
     */
    val allowed: Set<String> = emptySet(),
)
