package com.playchess2earn.chess.shared.maintenance

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant


class MaintenancePolicyTest {

    private val now: Instant = Instant.parse("2026-08-25T06:00:00Z")

    private fun policy(
        enabled: Boolean = true,
        backAt: Instant? = null,
        note: String? = null,
    ) = MaintenancePolicy(MaintenanceProperties(enabled = enabled, backAt = backAt, note = note))

    @Test
    fun `switched off, nothing is under maintenance`() {
        val policy = policy(enabled = false, backAt = now.plusSeconds(600))

        assertThat(policy.isUnderMaintenance()).isFalse()
        assertThat(policy.window(now).enabled).isFalse()
    }

    @Test
    fun `switched on without an estimate promises nothing`() {
        val window = policy(backAt = null).window(now)

        assertThat(window.enabled).isTrue()
        assertThat(window.backAt).isNull()
        assertThat(window.etaMinutes).isNull()
    }

    @Test
    fun `the estimate is the wait in minutes`() {
        val window = policy(backAt = Instant.parse("2026-08-25T06:25:00Z")).window(now)

        assertThat(window.etaMinutes).isEqualTo(25)
    }

    /** Half a minute left is "about 1 minute". Rounding down would say "about 0". */
    @Test
    fun `a part-minute wait rounds up`() {
        assertThat(policy(backAt = now.plusSeconds(30)).window(now).etaMinutes).isEqualTo(1)
    }

    /**
     * The one number a wall must never show. Work that overruns its estimate is
     * normal; a countdown that goes negative reads as a bug in the thing you are
     * already being told is broken.
     */
    @Test
    fun `an estimate that has already passed never goes negative`() {
        val window = policy(backAt = now.minusSeconds(600)).window(now)

        assertThat(window.etaMinutes).isEqualTo(0)
    }

    /** `MAINTENANCE_NOTE=` in an env file binds to "", not to absent. */
    @Test
    fun `a blank note counts as no note`() {
        assertThat(policy(note = "   ").window(now).note).isNull()
        assertThat(policy(note = "Database upgrade").window(now).note).isEqualTo("Database upgrade")
    }
}
