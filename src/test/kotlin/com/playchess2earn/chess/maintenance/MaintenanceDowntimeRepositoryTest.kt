package com.playchess2earn.chess.maintenance

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.shared.maintenance.MaintenanceProperties
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.Duration
import java.time.Instant

/**
 * How long the platform was down between two moments, read back from the
 * recorded windows on a real Postgres -- the figure every game clock leaves
 * out (EG-505). A window counts from when it went up until the resume grace
 * after it came down, an open one up to the moment asked about, and two that
 * touch count their shared time once.
 */
class MaintenanceDowntimeRepositoryTest : PostgresRepositoryTest() {
    @Autowired private lateinit var repository: MaintenanceWindowRepository

    private val grace = Duration.ofSeconds(30)

    private val service by lazy {
        MaintenanceWindowService(repository, MaintenanceProperties(resumeGrace = grace))
    }

    private val t0 = Instant.parse("2026-10-04T10:00:00Z")

    private fun at(seconds: Long): Instant = t0.plusSeconds(seconds)

    private fun window(
        from: Long,
        until: Long?,
    ) = repository.save(MaintenanceWindow(startedAt = at(from), endedAt = until?.let(::at)))

    @Test
    fun `no window, no downtime`() {
        assertThat(service.downtimeBetween(at(0), at(600))).isEqualTo(Duration.ZERO)
    }

    @Test
    fun `a window inside the span counts in full, with the grace after it`() {
        window(100, 170)

        assertThat(service.downtimeBetween(at(0), at(600))).isEqualTo(Duration.ofSeconds(70 + 30))
    }

    @Test
    fun `only the part inside the span counts, at either end`() {
        window(100, 170)

        // Raised before the span began.
        assertThat(service.downtimeBetween(at(150), at(600))).isEqualTo(Duration.ofSeconds(20 + 30))
        // The grace after it still running when the span ends.
        assertThat(service.downtimeBetween(at(0), at(185))).isEqualTo(Duration.ofSeconds(70 + 15))
    }

    @Test
    fun `a wall up across the whole span counts all of it`() {
        window(50, 500)

        assertThat(service.downtimeBetween(at(100), at(400))).isEqualTo(Duration.ofSeconds(300))
    }

    @Test
    fun `with no grace a window counts until it was lowered`() {
        window(100, 170)

        val noGrace = MaintenanceWindowService(repository, MaintenanceProperties(resumeGrace = Duration.ZERO))

        assertThat(noGrace.downtimeBetween(at(0), at(600))).isEqualTo(Duration.ofSeconds(70))
        assertThat(noGrace.downtimeBetween(at(170), at(600))).isEqualTo(Duration.ZERO)
    }

    @Test
    fun `a window still open counts up to the moment asked about`() {
        window(100, null)

        assertThat(service.downtimeBetween(at(0), at(160))).isEqualTo(Duration.ofSeconds(60))
    }

    @Test
    fun `a window long over counts nothing, and one just over counts the rest of its grace`() {
        window(100, 170)

        assertThat(service.downtimeBetween(at(300), at(600))).isEqualTo(Duration.ZERO)
        assertThat(service.downtimeBetween(at(190), at(600))).isEqualTo(Duration.ofSeconds(10))
    }

    @Test
    fun `a window raised after the span counts nothing`() {
        window(700, 800)

        assertThat(service.downtimeBetween(at(0), at(600))).isEqualTo(Duration.ZERO)
    }

    @Test
    fun `a wall raised again inside the last one's grace is not counted twice`() {
        window(100, 170)
        window(180, 200)

        // 100..200 + 30 s, as one stretch: the second window starts inside the
        // first one's grace.
        assertThat(service.downtimeBetween(at(0), at(600))).isEqualTo(Duration.ofSeconds(130))
    }

    @Test
    fun `two walls apart count each`() {
        window(100, 170)
        window(400, 410)

        assertThat(service.downtimeBetween(at(0), at(600))).isEqualTo(Duration.ofSeconds(100 + 40))
    }

    @Test
    fun `an empty or backwards span has no downtime`() {
        window(100, null)

        assertThat(service.downtimeBetween(at(160), at(160))).isEqualTo(Duration.ZERO)
        assertThat(service.downtimeBetween(at(160), at(120))).isEqualTo(Duration.ZERO)
    }
}
