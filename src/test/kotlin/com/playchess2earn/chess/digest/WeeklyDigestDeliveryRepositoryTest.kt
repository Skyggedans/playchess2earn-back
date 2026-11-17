package com.playchess2earn.chess.digest

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.settings.UserSettings
import com.playchess2earn.chess.settings.UserSettingsRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.Instant
import java.time.LocalDate
import java.util.Date

/**
 * The once-a-week guarantee, against Postgres (EG-765): a week is claimed
 * for a player by exactly one insert-or-advance, so a second run of the job,
 * on this replica or another, finds it taken and sends nothing.
 */
class WeeklyDigestDeliveryRepositoryTest : PostgresRepositoryTest() {
    @Autowired private lateinit var deliveries: WeeklyDigestDeliveryRepository

    @Autowired private lateinit var settings: UserSettingsRepository

    private val sentAt: Date = Date.from(Instant.parse("2026-11-16T08:00:00Z"))
    private val week: LocalDate = LocalDate.parse("2026-11-09")

    @Test
    fun `the first claim of a week takes it`() {
        assertThat(deliveries.claim(USER_ID, week, sentAt)).isEqualTo(1)
        assertThat(deliveries.findById(USER_ID).get().weekStart).isEqualTo(week)
    }

    @Test
    fun `a second claim of the same week takes nothing`() {
        deliveries.claim(USER_ID, week, sentAt)

        assertThat(deliveries.claim(USER_ID, week, sentAt)).isZero()
    }

    @Test
    fun `the next week is claimed over the last one`() {
        deliveries.claim(USER_ID, week, sentAt)

        assertThat(deliveries.claim(USER_ID, week.plusWeeks(1), sentAt)).isEqualTo(1)
        assertThat(deliveries.findById(USER_ID).get().weekStart).isEqualTo(week.plusWeeks(1))
    }

    @Test
    fun `a late rerun for an earlier week takes nothing once a later one was sent`() {
        deliveries.claim(USER_ID, week, sentAt)

        assertThat(deliveries.claim(USER_ID, week.minusWeeks(1), sentAt)).isZero()
        assertThat(deliveries.findById(USER_ID).get().weekStart).isEqualTo(week)
    }

    @Test
    fun `one player's week is not another player's`() {
        deliveries.claim(USER_ID, week, sentAt)

        assertThat(deliveries.claim(USER_ID + 1, week, sentAt)).isEqualTo(1)
    }

    @Test
    fun `the recipients are exactly the players whose digest is on`() {
        settings.saveAndFlush(UserSettings(userId = 1L, weeklyDigest = true))
        settings.saveAndFlush(UserSettings(userId = 2L, weeklyDigest = false))
        settings.saveAndFlush(UserSettings(userId = 3L, weeklyDigest = true))

        assertThat(settings.findWeeklyDigestUserIds()).containsExactly(1L, 3L)
    }

    private companion object {
        const val USER_ID = 41L
    }
}
