package com.playchess2earn.chess.analysis

import com.playchess2earn.chess.PostgresRepositoryTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.LocalDate

/**
 * The coach's daily allowance, run on Postgres (EG-794). The service tests go
 * through a mock, so the conditional upsert that refuses the third question is
 * proved here or nowhere.
 */
class CoachQuestionUsageRepositoryTest : PostgresRepositoryTest() {
    @Autowired private lateinit var usage: CoachQuestionUsageRepository

    private val today = LocalDate.of(2026, 11, 23)

    @Test
    fun `two free questions a day are counted and the third is refused`() {
        assertThat(usage.reserve(7, today, 2)).isEqualTo(1)
        assertThat(usage.reserve(7, today, 2)).isEqualTo(1)
        assertThat(usage.reserve(7, today, 2)).isEqualTo(0)

        assertThat(usage.questionsOn(7, today)).isEqualTo(2)
    }

    @Test
    fun `the next day, and another player, start from nothing`() {
        usage.reserve(7, today, 2)
        usage.reserve(7, today, 2)

        assertThat(usage.reserve(7, today.plusDays(1), 2)).isEqualTo(1)
        assertThat(usage.reserve(8, today, 2)).isEqualTo(1)
        assertThat(usage.questionsOn(9, today)).isZero()
    }

    @Test
    fun `a question given back frees its place, and nothing goes below zero`() {
        usage.reserve(7, today, 2)
        usage.reserve(7, today, 2)

        usage.release(7, today)

        assertThat(usage.questionsOn(7, today)).isEqualTo(1)
        assertThat(usage.reserve(7, today, 2)).isEqualTo(1)

        usage.release(7, today)
        usage.release(7, today)
        usage.release(7, today)

        assertThat(usage.questionsOn(7, today)).isZero()
    }
}
