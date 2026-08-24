package com.playchess2earn.chess.sponsor

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * Who may earn from a mission — pure, so it can be asked the awkward questions.
 *
 * The floor exists for one reason: fresh multi-accounts must not be able to
 * farm a sponsor's budget. Every case here is a way that could go wrong.
 */
class MissionEligibilityTest {
    private val now: Instant = Instant.parse("2026-08-24T12:00:00Z")

    @Test
    fun `an ordinary account clears the floor`() {
        assertThat(verdict()).isEqualTo(MissionEligibilityVerdict.ELIGIBLE)
    }

    @Test
    fun `a reputation below the floor is refused`() {
        assertThat(verdict(reputation = 40)).isEqualTo(MissionEligibilityVerdict.REPUTATION_TOO_LOW)
    }

    @Test
    fun `an account younger than the floor is refused`() {
        // The anti-farm layer: a multi-account made this morning does not see
        // money missions at all.
        assertThat(verdict(ageDays = 2)).isEqualTo(MissionEligibilityVerdict.ACCOUNT_TOO_NEW)
    }

    @Test
    fun `the age floor is inclusive on its own boundary`() {
        // Exactly seven days old passes a seven-day floor. An off-by-one here
        // would silently refuse everybody on their qualifying day.
        assertThat(verdict(ageDays = 7)).isEqualTo(MissionEligibilityVerdict.ELIGIBLE)
    }

    @Test
    fun `a locked account earns nothing`() {
        assertThat(verdict(isLocked = true)).isEqualTo(MissionEligibilityVerdict.ACCOUNT_LOCKED)
    }

    @Test
    fun `a mission that wants entrants refuses a passer-by`() {
        assertThat(verdict(requiresJoined = true, hasJoined = false))
            .isEqualTo(MissionEligibilityVerdict.NOT_IN_THE_EVENT)

        assertThat(verdict(requiresJoined = true, hasJoined = true))
            .isEqualTo(MissionEligibilityVerdict.ELIGIBLE)
    }

    @Test
    fun `a closed mission is refused before anything about the player is read`() {
        // Cheapest and most fundamental first: a player should be told the
        // mission is over rather than that their reputation is too low for it.
        assertThat(
            verdict(status = SponsorMissionStatus.ENDED, reputation = 0, isLocked = true),
        ).isEqualTo(MissionEligibilityVerdict.MISSION_CLOSED)
    }

    @Test
    fun `a lock outranks a floor, because it is a different kind of no`() {
        assertThat(verdict(reputation = 0, isLocked = true))
            .isEqualTo(MissionEligibilityVerdict.ACCOUNT_LOCKED)
    }

    private fun verdict(
        status: SponsorMissionStatus = SponsorMissionStatus.ACTIVE,
        reputation: Int = 80,
        ageDays: Long = 30,
        isLocked: Boolean = false,
        requiresJoined: Boolean = false,
        hasJoined: Boolean = false,
    ): MissionEligibilityVerdict = MissionEligibility.evaluate(
        mission = mission(status, requiresJoined),
        candidate = MissionCandidate(
            userId = 1,
            reputation = reputation,
            registeredAt = now.minus(ageDays, ChronoUnit.DAYS),
            isLocked = isLocked,
            hasJoinedEvent = hasJoined,
        ),
        now = now,
    )

    private fun mission(status: SponsorMissionStatus, requiresJoined: Boolean) = SponsorMission(
        campaign = mock(),
        template = MissionTemplate.FINISH_EVENT,
        status = status,
        rewardAmount = BigDecimal("2"),
        totalBudget = BigDecimal("400"),
        minReputation = 60,
        minAccountAgeDays = 7,
        requiresJoinedEvent = requiresJoined,
    )

    /** The campaign is not read here — that is the point of a pure evaluator. */
    private fun mock(): SponsorCampaign = SponsorCampaign(
        sponsor = Sponsor(slug = "nordwing", name = "NORDWING"),
        name = "Spring arenas",
    )
}
