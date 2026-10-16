package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.PostgresRepositoryTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.LocalDate

/**
 * Who a mission's FUND frame goes to (EG-597).
 *
 * Only the players holding an open claim on that mission -- ACTIVE or
 * CLAIMABLE -- hear that its fund moved: a paid or lapsed claim has nothing
 * left to collect, and a player with no claim must not learn about a mission
 * at all (the anti-farm rule). One query for all of them, each once, though a
 * per-day mission gives one player a claim a day.
 */
class SponsorMissionClaimRepositoryTest : PostgresRepositoryTest() {
    @Autowired private lateinit var sponsors: SponsorRepository

    @Autowired private lateinit var campaigns: SponsorCampaignRepository

    @Autowired private lateinit var missions: SponsorMissionRepository

    @Autowired private lateinit var claims: SponsorMissionClaimRepository

    @Test
    fun `a mission's open holders are the players with an active or claimable claim on it, each once`() {
        val brand = sponsors.save(Sponsor(slug = "eg597-holders", name = "EG597"))
        val campaign = campaigns.save(SponsorCampaign(sponsor = brand, name = "eg597"))
        val mission = activeMission(campaign)
        val another = activeMission(campaign)

        claim(mission, ACTIVE_TWICE, MissionClaimState.ACTIVE, LocalDate.parse("2026-10-15"))
        claim(mission, ACTIVE_TWICE, MissionClaimState.ACTIVE, LocalDate.parse("2026-10-16"))
        claim(mission, WAITING, MissionClaimState.CLAIMABLE)
        claim(mission, COLLECTED, MissionClaimState.PAID)
        claim(mission, LAPSED, MissionClaimState.EXPIRED)
        claim(another, ELSEWHERE, MissionClaimState.ACTIVE)

        assertThat(claims.openHolderIds(mission.id!!)).containsExactlyInAnyOrder(ACTIVE_TWICE, WAITING)
    }

    @Test
    fun `a mission nobody holds an open claim on has no open holders`() {
        val brand = sponsors.save(Sponsor(slug = "eg597-none", name = "EG597 none"))
        val campaign = campaigns.save(SponsorCampaign(sponsor = brand, name = "eg597 none"))
        val mission = activeMission(campaign)

        claim(mission, COLLECTED, MissionClaimState.PAID)

        assertThat(claims.openHolderIds(mission.id!!)).isEmpty()
    }

    private fun activeMission(campaign: SponsorCampaign): SponsorMission =
        missions.save(
            SponsorMission(
                campaign = campaign,
                template = MissionTemplate.SOLVE_PUZZLE,
                status = SponsorMissionStatus.ACTIVE,
                capPerDay = 1,
            ),
        )

    private fun claim(
        mission: SponsorMission,
        userId: Long,
        state: MissionClaimState,
        period: LocalDate = SponsorMissionClaim.ONCE,
    ) {
        claims.save(
            SponsorMissionClaim(
                mission = mission,
                userId = userId,
                period = period,
                state = state,
                progress = 1,
            ),
        )
    }

    private companion object {
        const val ACTIVE_TWICE = 11L
        const val WAITING = 12L
        const val COLLECTED = 13L
        const val LAPSED = 14L
        const val ELSEWHERE = 15L
    }
}
