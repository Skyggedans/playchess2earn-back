package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.PostgresRepositoryTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.math.BigDecimal

/**
 * A mission frame's fund is the row as the change left it (EG-597).
 *
 * `promise`, `markExhausted`, `pay` and `end` are conditional updates that do
 * not clear the persistence context, so the mission the transaction loaded
 * keeps the money and status it was read with -- and `findById` answers that
 * same instance. A frame built from it would tell a player who just took a
 * share of the budget that the budget is still whole. The fund read is a
 * query of scalars, which comes from the row.
 *
 * All in one transaction, as the service runs it.
 */
class SponsorMissionRepositoryTest : PostgresRepositoryTest() {
    @Autowired private lateinit var sponsors: SponsorRepository

    @Autowired private lateinit var campaigns: SponsorCampaignRepository

    @Autowired private lateinit var missions: SponsorMissionRepository

    @Test
    fun `the fund is read off the row as each conditional update left it, not off the instance the transaction holds`() {
        val brand = sponsors.save(Sponsor(slug = "eg597-fund", name = "EG597 fund"))
        val campaign = campaigns.save(SponsorCampaign(sponsor = brand, name = "eg597 fund"))
        val id =
            missions
                .save(
                    SponsorMission(
                        campaign = campaign,
                        template = MissionTemplate.SOLVE_PUZZLE,
                        status = SponsorMissionStatus.ACTIVE,
                        rewardAmount = REWARD,
                        totalBudget = BigDecimal("4.00"),
                    ),
                ).id!!

        assertThat(missions.promise(id, REWARD)).isEqualTo(1)
        assertThat(fund(id)).isEqualTo(Fund("4.00", paid = "0.00", committed = "2.00", SponsorMissionStatus.ACTIVE))

        missions.markExhausted(id)
        assertThat(fund(id)).isEqualTo(Fund("4.00", paid = "0.00", committed = "2.00", SponsorMissionStatus.EXHAUSTED))

        assertThat(missions.pay(id, REWARD)).isEqualTo(1)
        assertThat(fund(id)).isEqualTo(Fund("4.00", paid = "2.00", committed = "0.00", SponsorMissionStatus.EXHAUSTED))

        missions.end(id)
        assertThat(fund(id)).isEqualTo(Fund("4.00", paid = "2.00", committed = "0.00", SponsorMissionStatus.ENDED))
    }

    @Test
    fun `a mission that does not exist has no fund`() {
        assertThat(missions.findFundById(-1L)).isNull()
    }

    /** The fund row, its amounts as plain strings at two places. */
    private fun fund(id: Long): Fund {
        val row = missions.findFundById(id)!!

        return Fund(
            total = row.getTotalBudget().setScale(2).toPlainString(),
            paid = row.getPaid().setScale(2).toPlainString(),
            committed = row.getCommitted().setScale(2).toPlainString(),
            status = row.getStatus(),
        )
    }

    private data class Fund(
        val total: String,
        val paid: String,
        val committed: String,
        val status: SponsorMissionStatus,
    )

    private companion object {
        val REWARD = BigDecimal("2.00")
    }
}
