package com.playchess2earn.chess.maintenance

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import java.time.Duration
import java.time.Instant


class MaintenanceStateAdapterTest {
    private val service = mock(MaintenanceWindowService::class.java)

    private val window = MaintenanceWindow(
        id = 1,
        startedAt = Instant.parse("2026-08-25T06:00:00Z"),
        endsAt = Instant.parse("2026-08-25T06:30:00Z"),
        note = "Index rebuild",
    )

    /**
     * This is read on every single request by the wall's interceptor, so the
     * question that matters is how often it reaches the database.
     */
    @Test
    fun `repeated reads cost one query`() {
        given(service.current()).willReturn(window)

        val adapter = MaintenanceStateAdapter(service)

        repeat(50) { adapter.current() }

        verify(service, times(1)).current()
    }

    @Test
    fun `it reports what the window says`() {
        given(service.current()).willReturn(window)

        val snapshot = MaintenanceStateAdapter(service).current()

        assertThat(snapshot?.startedAt).isEqualTo(window.startedAt)
        assertThat(snapshot?.endsAt).isEqualTo(window.endsAt)
        assertThat(snapshot?.note).isEqualTo("Index rebuild")
    }

    @Test
    fun `an absent window is cached too, so a healthy platform is not queried per request`() {
        given(service.current()).willReturn(null)

        val adapter = MaintenanceStateAdapter(service)

        repeat(20) { assertThat(adapter.current()).isNull() }

        verify(service, times(1)).current()
    }

    /** The admin who just raised the wall must not have to wait out a cache. */
    @Test
    fun `invalidating makes the next read go back to the database`() {
        given(service.current()).willReturn(null)

        val adapter = MaintenanceStateAdapter(service)

        adapter.current()

        given(service.current()).willReturn(window)
        adapter.invalidate()

        assertThat(adapter.current()).isNotNull()
        verify(service, times(2)).current()
    }

    @Test
    fun `a zero ttl disables the cache entirely`() {
        given(service.current()).willReturn(window)

        val adapter = MaintenanceStateAdapter(service, ttlMillis = 0)

        repeat(3) { adapter.current() }

        verify(service, times(3)).current()
    }

    /** Asked about the past by an hourly sweep — no reason to cache it. */
    @Test
    fun `the history question goes straight through`() {
        val from = Instant.parse("2026-08-24T06:00:00Z")
        val to = Instant.parse("2026-08-25T06:00:00Z")

        given(service.wasDownBetween(from, to)).willReturn(true)

        assertThat(MaintenanceStateAdapter(service).wasDownBetween(from, to)).isTrue()
    }

    /**
     * Whether a clock has run out must not depend on which replica asks: the
     * cache that lets a second replica see the wall up to five seconds late
     * would let it settle a game on time behind a wall it has not noticed.
     */
    @Test
    fun `downtime is read from the windows every time, never from the cache`() {
        val from = Instant.parse("2026-10-04T10:00:00Z")
        val to = Instant.parse("2026-10-04T10:05:00Z")

        given(service.current()).willReturn(null)
        given(service.downtimeBetween(from, to)).willReturn(Duration.ofSeconds(40))

        val adapter = MaintenanceStateAdapter(service)

        // The cache says the platform is up; the table says otherwise.
        assertThat(adapter.current()).isNull()

        repeat(3) { assertThat(adapter.downtimeBetween(from, to)).isEqualTo(Duration.ofSeconds(40)) }

        verify(service, times(3)).downtimeBetween(from, to)
    }
}
