package com.playchess2earn.chess.shared.geo

import org.springframework.stereotype.Component

@Component
class GeoPolicy(
    private val properties: GeoProperties,
) {
    fun decide(country: String?): GeoDecision {
        if (!properties.enabled) return GeoDecision.ALLOWED

        val code = country?.uppercase() ?: return properties.onResolutionFailure

        // Order is deliberate and fails safe on a config typo: a country named in
        // BOTH `blocked` and `allowed` is blocked. The reverse would turn a
        // copy-paste slip into open real-money play in a jurisdiction that
        // someone had explicitly written down as closed.
        if (code in normalised(properties.blocked)) return GeoDecision.BLOCKED
        if (code in normalised(properties.freePlayOnly)) return GeoDecision.FREE_PLAY_ONLY

        return if (properties.allowed.isEmpty() || code in normalised(properties.allowed)) {
            GeoDecision.ALLOWED
        } else {
            GeoDecision.BLOCKED
        }
    }

    /** `GEO_BLOCKED=us,gb` must behave the same as `US,GB`. */
    private fun normalised(codes: Set<String>): Set<String> = codes.mapTo(mutableSetOf()) { it.trim().uppercase() }
}
