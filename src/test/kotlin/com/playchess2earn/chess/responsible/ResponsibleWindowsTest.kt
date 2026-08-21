package com.playchess2earn.chess.responsible

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant

/** The screen promises "midnight, Monday and the 1st (UTC)". This is that. */
class ResponsibleWindowsTest {
    // Wednesday 2026-08-19, 13:45:12 UTC.
    private val wednesday = Instant.parse("2026-08-19T13:45:12Z")

    @Test
    fun `a daily window starts at UTC midnight and ends at the next one`() {
        assertThat(ResponsibleWindows.start(ResponsiblePeriod.DAY, wednesday))
            .isEqualTo(Instant.parse("2026-08-19T00:00:00Z"))
        assertThat(ResponsibleWindows.end(ResponsiblePeriod.DAY, wednesday))
            .isEqualTo(Instant.parse("2026-08-20T00:00:00Z"))
    }

    @Test
    fun `a weekly window starts on Monday`() {
        assertThat(ResponsibleWindows.start(ResponsiblePeriod.WEEK, wednesday))
            .isEqualTo(Instant.parse("2026-08-17T00:00:00Z"))
        assertThat(ResponsibleWindows.end(ResponsiblePeriod.WEEK, wednesday))
            .isEqualTo(Instant.parse("2026-08-24T00:00:00Z"))
    }

    @Test
    fun `Sunday belongs to the week that began before it, not the one about to start`() {
        val sunday = Instant.parse("2026-08-23T23:59:59Z")

        assertThat(ResponsibleWindows.start(ResponsiblePeriod.WEEK, sunday))
            .isEqualTo(Instant.parse("2026-08-17T00:00:00Z"))
    }

    @Test
    fun `a monthly window starts on the 1st and ends on the 1st of the next month`() {
        assertThat(ResponsibleWindows.start(ResponsiblePeriod.MONTH, wednesday))
            .isEqualTo(Instant.parse("2026-08-01T00:00:00Z"))
        assertThat(ResponsibleWindows.end(ResponsiblePeriod.MONTH, wednesday))
            .isEqualTo(Instant.parse("2026-09-01T00:00:00Z"))
    }

    @Test
    fun `a December month rolls over into the next year`() {
        val december = Instant.parse("2026-12-14T08:00:00Z")

        assertThat(ResponsibleWindows.end(ResponsiblePeriod.MONTH, december))
            .isEqualTo(Instant.parse("2027-01-01T00:00:00Z"))
    }

    @Test
    fun `an instant exactly on a boundary belongs to the period it opens`() {
        val midnight = Instant.parse("2026-08-19T00:00:00Z")

        assertThat(ResponsibleWindows.start(ResponsiblePeriod.DAY, midnight)).isEqualTo(midnight)
    }
}
