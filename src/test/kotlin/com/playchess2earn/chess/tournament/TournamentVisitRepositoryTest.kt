package com.playchess2earn.chess.tournament

import com.playchess2earn.chess.PostgresRepositoryTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.LocalDate

/**
 * Counting a page open must never be able to fail the page.
 *
 * The first version saved and caught the constraint violation. Catching it is
 * not enough: the persistence context is broken by then, so the commit threw
 * after the handler had already returned its tournament, and opening the same
 * page twice in one day answered 409.
 */
class TournamentVisitRepositoryTest : PostgresRepositoryTest() {
    @Autowired private lateinit var visits: TournamentVisitRepository

    private val today: LocalDate = LocalDate.of(2026, 8, 28)

    @Test
    fun `a second open by the same device on the same day is not a second visit`() {
        visits.recordVisit("arena-1", "device-a", today)
        visits.recordVisit("arena-1", "device-a", today)

        assertThat(visits.countByTournamentIdAndDay("arena-1", today)).isEqualTo(1)
    }

    @Test
    fun `and does not throw, so the read it rides on still answers`() {
        visits.recordVisit("arena-1", "device-a", today)

        assertThat(visits.recordVisit("arena-1", "device-a", today)).isZero()
    }

    @Test
    fun `the same device counts once on each tournament it opens`() {
        // The key is per tournament, not per person: a sponsor's panel asks
        // about this event, and somebody who reads two of them today has
        // opened two pages.
        visits.recordVisit("arena-1", "device-a", today)
        visits.recordVisit("arena-2", "device-a", today)

        assertThat(visits.countByTournamentIdAndDay("arena-1", today)).isEqualTo(1)
        assertThat(visits.countByTournamentIdAndDay("arena-2", today)).isEqualTo(1)
    }

    @Test
    fun `two devices are two visitors, and tomorrow is a new day`() {
        visits.recordVisit("arena-1", "device-a", today)
        visits.recordVisit("arena-1", "device-b", today)
        visits.recordVisit("arena-1", "device-a", today.plusDays(1))

        assertThat(visits.countByTournamentIdAndDay("arena-1", today)).isEqualTo(2)
        assertThat(visits.countByTournamentIdAndDay("arena-1", today.plusDays(1))).isEqualTo(1)
    }
}
