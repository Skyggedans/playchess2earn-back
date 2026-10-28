package com.playchess2earn.chess.sponsor

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.math.BigDecimal

/**
 * What a mission's fund has left, as one arithmetic (EG-629).
 *
 * It was written twice — once on [SponsorMission] for the REST answer, once
 * over the [SponsorMissionFund] projection for the push frame — and two copies
 * of a subtraction with a clamp on it are two things to drift. Both now call
 * [missionFundLeft], and the clamp is the part worth pinning: a mission whose
 * commitments exceed its budget has nothing left, not a negative amount, and a
 * client showing "-2 left" would be a worse answer than zero.
 */
class MissionFundFormulaTest {
    @Test
    fun `what is left is the budget less what is paid and what is promised`() {
        assertThat(missionFundLeft(BigDecimal("400"), BigDecimal("30"), BigDecimal("12")))
            .isEqualByComparingTo("358")
    }

    @Test
    fun `a fund committed past its budget has nothing left, not a negative`() {
        // Reachable: a brand may reduce a budget under commitments already made.
        assertThat(missionFundLeft(BigDecimal("10"), BigDecimal("6"), BigDecimal("8")))
            .isEqualByComparingTo("0")
    }

    @Test
    fun `a mission with no budget at all has nothing left`() {
        assertThat(missionFundLeft(BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO))
            .isEqualByComparingTo("0")
    }

    @Test
    fun `the entity answers with the same arithmetic`() {
        val mission =
            SponsorMission(
                campaign = SponsorCampaign(
                    sponsor = Sponsor(slug = "nordwing", name = "NORDWING"),
                    name = "Spring arenas",
                ),
                template = MissionTemplate.FINISH_EVENT,
                status = SponsorMissionStatus.ACTIVE,
                rewardAmount = BigDecimal("2"),
                totalBudget = BigDecimal("10"),
                paid = BigDecimal("4"),
                committed = BigDecimal("2"),
            )

        assertThat(mission.available).isEqualByComparingTo("4")
        assertThat(mission.canPromise(BigDecimal("4"))).isTrue()
        assertThat(mission.canPromise(BigDecimal("5"))).isFalse()
    }

    @Test
    fun `only EXHAUSTED says the budget has run out`() {
        assertThat(SponsorMissionStatus.EXHAUSTED.hasRunOut).isTrue()

        SponsorMissionStatus.entries
            .filterNot { it == SponsorMissionStatus.EXHAUSTED }
            .forEach { assertThat(it.hasRunOut).`as`("%s", it).isFalse() }
    }
}
