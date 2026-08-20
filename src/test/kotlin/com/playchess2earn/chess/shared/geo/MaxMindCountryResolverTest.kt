package com.playchess2earn.chess.shared.geo

import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path


class MaxMindCountryResolverTest {

    private fun resolver(path: String) =
        MaxMindCountryResolver(GeoProperties(enabled = true, databasePath = path), SimpleMeterRegistry())

    /**
     * The database is maintained by a sidecar and may simply not be there yet.
     * Every one of these must be inert rather than fatal — the app boots with
     * this bean, and a throw here would be a crash loop over a missing file.
     */
    @Test
    fun `a missing database resolves to null without throwing`() {
        assertThat(resolver("/nonexistent/GeoLite2-Country.mmdb").countryOf("203.0.113.7")).isNull()
    }

    @Test
    fun `a directory where the database should be resolves to null`(@TempDir dir: Path) {
        assertThat(resolver(dir.toString()).countryOf("203.0.113.7")).isNull()
    }

    @Test
    fun `a corrupt database resolves to null`(@TempDir dir: Path) {
        val file = dir.resolve("GeoLite2-Country.mmdb").toFile()

        file.writeText("this is not an mmdb")

        assertThat(resolver(file.path).countryOf("203.0.113.7")).isNull()
    }

    @Test
    fun `a null or unparseable address resolves to null`() {
        val subject = resolver("/nonexistent/GeoLite2-Country.mmdb")

        assertThat(subject.countryOf(null)).isNull()
        assertThat(subject.countryOf("not-an-ip")).isNull()
    }

    @Test
    fun `reloading against a missing file is a no-op, not a failure`() {
        resolver("/nonexistent/GeoLite2-Country.mmdb").reloadIfChanged()
    }

    /** Fail-open is invisible in behaviour; the gauge is how an operator finds out. */
    @Test
    fun `an unloaded database reports zero on the gauge`() {
        val registry = SimpleMeterRegistry()

        MaxMindCountryResolver(
            GeoProperties(enabled = true, databasePath = "/nonexistent/GeoLite2-Country.mmdb"),
            registry,
        )

        assertThat(registry.get("geo.database.loaded").gauge().value()).isEqualTo(0.0)
    }
}
