package com.playchess2earn.chess.shared.geo

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource


class GeoPolicyTest {

    private fun policy(
        enabled: Boolean = true,
        blocked: Set<String> = emptySet(),
        freePlayOnly: Set<String> = emptySet(),
        allowed: Set<String> = emptySet(),
        onResolutionFailure: GeoDecision = GeoDecision.ALLOWED,
    ) = GeoPolicy(
        GeoProperties(
            enabled = enabled,
            blocked = blocked,
            freePlayOnly = freePlayOnly,
            allowed = allowed,
            onResolutionFailure = onResolutionFailure,
        ),
    )

    @Test
    fun `switched off, every country is allowed`() {
        assertThat(policy(enabled = false, blocked = setOf("US")).decide("US"))
            .isEqualTo(GeoDecision.ALLOWED)
    }

    @ParameterizedTest
    @EnumSource(GeoDecision::class)
    fun `an unresolvable country gets the configured failure decision`(fallback: GeoDecision) {
        assertThat(policy(onResolutionFailure = fallback).decide(null)).isEqualTo(fallback)
    }

    /**
     * The typo-safety property. A country written into two lists by mistake must
     * be refused rather than admitted — the reverse would turn a copy-paste slip
     * into open real-money play somewhere explicitly written down as closed.
     */
    @Test
    fun `blocked wins over free-play-only and over allowed`() {
        val subject = policy(
            blocked = setOf("US"),
            freePlayOnly = setOf("US"),
            allowed = setOf("US"),
        )

        assertThat(subject.decide("US")).isEqualTo(GeoDecision.BLOCKED)
    }

    @Test
    fun `free-play-only wins over allowed`() {
        assertThat(policy(freePlayOnly = setOf("DE"), allowed = setOf("DE")).decide("DE"))
            .isEqualTo(GeoDecision.FREE_PLAY_ONLY)
    }

    @Test
    fun `an empty allowlist means denylist mode`() {
        assertThat(policy(blocked = setOf("US")).decide("FR")).isEqualTo(GeoDecision.ALLOWED)
    }

    @Test
    fun `a non-empty allowlist blocks everything unlisted`() {
        val subject = policy(allowed = setOf("DE", "FR"))

        assertThat(subject.decide("DE")).isEqualTo(GeoDecision.ALLOWED)
        assertThat(subject.decide("US")).isEqualTo(GeoDecision.BLOCKED)
    }

    /** `GEO_BLOCKED=us` must behave the same as `GEO_BLOCKED=US`. */
    @Test
    fun `case and surrounding whitespace do not change the answer`() {
        val subject = policy(blocked = setOf(" us ", "gb"))

        assertThat(subject.decide("US")).isEqualTo(GeoDecision.BLOCKED)
        assertThat(subject.decide("us")).isEqualTo(GeoDecision.BLOCKED)
        assertThat(subject.decide("GB")).isEqualTo(GeoDecision.BLOCKED)
    }
}
