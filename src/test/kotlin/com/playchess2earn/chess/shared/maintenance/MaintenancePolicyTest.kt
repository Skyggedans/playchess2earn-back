package com.playchess2earn.chess.shared.maintenance

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import java.time.Instant


class MaintenancePolicyTest {

    private val now: Instant = Instant.parse("2026-08-25T06:00:00Z")

    private fun policy(
        enabled: Boolean = false,
        backAt: Instant? = null,
        note: String? = null,
        window: MaintenanceWindowSnapshot? = null,
    ): MaintenancePolicy {
        val state = mock(MaintenanceStatePort::class.java)

        given(state.current()).willReturn(window)

        return MaintenancePolicy(
            MaintenanceProperties(enabled = enabled, backAt = backAt, note = note),
            state,
        )
    }

    private fun window(endsAt: Instant? = null, note: String? = null) =
        MaintenanceWindowSnapshot(startedAt = now.minusSeconds(60), endsAt = endsAt, note = note)

    @Test
    fun `nothing set means the platform is up`() {
        val policy = policy()

        assertThat(policy.isUnderMaintenance()).isFalse()
        assertThat(policy.announcement(now).enabled).isFalse()
    }

    @Test
    fun `the config flag alone raises the wall`() {
        assertThat(policy(enabled = true).isUnderMaintenance()).isTrue()
    }

    @Test
    fun `an open window alone raises the wall`() {
        assertThat(policy(window = window()).isUnderMaintenance()).isTrue()
    }

    @Test
    fun `switched on without an estimate promises nothing`() {
        val announcement = policy(enabled = true).announcement(now)

        assertThat(announcement.enabled).isTrue()
        assertThat(announcement.backAt).isNull()
        assertThat(announcement.etaMinutes).isNull()
    }

    @Test
    fun `the estimate is the wait in minutes`() {
        val announcement =
            policy(enabled = true, backAt = Instant.parse("2026-08-25T06:25:00Z")).announcement(now)

        assertThat(announcement.etaMinutes).isEqualTo(25)
    }

    /** Half a minute left is "about 1 minute". Rounding down would say "about 0". */
    @Test
    fun `a part-minute wait rounds up`() {
        assertThat(policy(enabled = true, backAt = now.plusSeconds(30)).announcement(now).etaMinutes)
            .isEqualTo(1)
    }

    /**
     * The one number a wall must never show. Work that overruns its estimate is
     * normal; a countdown that goes negative reads as a bug in the thing you are
     * already being told is broken.
     */
    @Test
    fun `an estimate that has already passed never goes negative`() {
        assertThat(policy(enabled = true, backAt = now.minusSeconds(600)).announcement(now).etaMinutes)
            .isEqualTo(0)
    }

    /** `MAINTENANCE_NOTE=` in an env file binds to "", not to absent. */
    @Test
    fun `a blank note counts as no note`() {
        assertThat(policy(enabled = true, note = "   ").announcement(now).note).isNull()
        assertThat(policy(enabled = true, note = "Database upgrade").announcement(now).note)
            .isEqualTo("Database upgrade")
    }

    @Test
    fun `a window supplies its own estimate and note`() {
        val announcement =
            policy(window = window(endsAt = now.plusSeconds(900), note = "Index rebuild"))
                .announcement(now)

        assertThat(announcement.enabled).isTrue()
        assertThat(announcement.etaMinutes).isEqualTo(15)
        assertThat(announcement.note).isEqualTo("Index rebuild")
    }

    /**
     * Config is the deploy-time decision and the one that still works when the
     * database is the thing being worked on, so it is not overridden by a row in
     * the database it may not be able to read.
     */
    @Test
    fun `the config flag outranks a window`() {
        val announcement =
            policy(
                enabled = true,
                backAt = now.plusSeconds(60),
                window = window(endsAt = now.plusSeconds(3600), note = "ignored"),
            ).announcement(now)

        assertThat(announcement.etaMinutes).isEqualTo(1)
        assertThat(announcement.note).isNull()
    }
}
