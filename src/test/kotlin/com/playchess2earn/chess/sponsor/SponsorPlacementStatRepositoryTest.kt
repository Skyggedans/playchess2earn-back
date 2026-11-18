package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.PostgresRepositoryTest
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.LocalDate

/**
 * The beacon's upsert, run on Postgres (EG-785). Every other test of the
 * beacon goes through a fake, so the `ON CONFLICT` target and the sum are
 * proved here or nowhere.
 */
class SponsorPlacementStatRepositoryTest : PostgresRepositoryTest() {
    @Autowired private lateinit var stats: SponsorPlacementStatRepository

    @Autowired private lateinit var entityManager: EntityManager

    private val today = LocalDate.of(2026, 11, 19)

    private fun bump(
        sponsorId: Long = 7,
        placement: SponsorBeaconPlacement = SponsorBeaconPlacement.TOURNAMENT_HERO,
        kind: SponsorBeaconKind = SponsorBeaconKind.IMPRESSION,
        day: LocalDate = today,
    ) {
        stats.increment(sponsorId, placement.name, kind.name, day)
    }

    @Test
    fun `a day's beacons for one placement add up on a single row`() {
        bump()
        bump()
        bump()
        entityManager.clear()

        assertThat(stats.findAll()).singleElement().satisfies({
            assertThat(it.total).isEqualTo(3)
            assertThat(it.placement).isEqualTo(SponsorBeaconPlacement.TOURNAMENT_HERO)
            assertThat(it.kind).isEqualTo(SponsorBeaconKind.IMPRESSION)
        })
    }

    @Test
    fun `another day, placement or kind opens a row of its own`() {
        bump()
        bump(day = today.minusDays(1))
        bump(placement = SponsorBeaconPlacement.LOBBY_ROW)
        bump(kind = SponsorBeaconKind.CLICK)
        entityManager.clear()

        assertThat(stats.findAll()).hasSize(4)
    }

    @Test
    fun `a brand's total of a kind sums every placement and day, and nobody else's`() {
        bump()
        bump()
        bump(day = today.minusDays(3))
        bump(placement = SponsorBeaconPlacement.WINNER_BADGE)
        bump(kind = SponsorBeaconKind.CLICK)
        bump(sponsorId = 8)

        assertThat(stats.totalOf(7, SponsorBeaconKind.IMPRESSION)).isEqualTo(4)
        assertThat(stats.totalOf(7, SponsorBeaconKind.CLICK)).isEqualTo(1)
        assertThat(stats.totalOf(9, SponsorBeaconKind.IMPRESSION)).isZero()
    }
}
