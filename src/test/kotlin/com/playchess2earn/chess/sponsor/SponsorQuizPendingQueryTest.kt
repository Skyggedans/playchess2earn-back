package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.PostgresRepositoryTest
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.util.Date

/**
 * The admin quiz queue in one query (EG-629).
 *
 * The queue's row carries the brand that wrote the quiz, which lives three
 * lazy associations away — quiz → mission → campaign → sponsor. Reading them
 * per row is a select each, three per quiz, on a page that exists to be
 * scanned: a queue of forty quizzes was a hundred and twenty queries. It never
 * showed up as a failure because `open-in-view` keeps a session open for the
 * request and answers each one.
 *
 * `NOT_SUPPORTED` on the class, like `KycAdminQueryIntegrationTest`: with the
 * session closed, a chain the query did not fetch throws rather than quietly
 * issuing another select, which is what makes the fetch assertable at all.
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class SponsorQuizPendingQueryTest : PostgresRepositoryTest() {
    @Autowired private lateinit var sponsors: SponsorRepository

    @Autowired private lateinit var campaigns: SponsorCampaignRepository

    @Autowired private lateinit var missions: SponsorMissionRepository

    @Autowired private lateinit var quizzes: SponsorQuizRepository

    @BeforeEach
    fun setUp() {
        quizzes.deleteAll()
        missions.deleteAll()
        campaigns.deleteAll()
        sponsors.deleteAll()

        val brand = sponsors.save(Sponsor(slug = "nordwing", name = "NORDWING", status = SponsorStatus.VERIFIED))

        val campaign =
            campaigns.save(
                SponsorCampaign(
                    sponsor = brand,
                    name = "Spring arenas",
                    status = SponsorCampaignStatus.LIVE,
                    missionBudget = BigDecimal("400"),
                    fundedByUserId = 1L,
                    fundedAt = Date(),
                ),
            )

        listOf("one", "two", "three").forEach { name ->
            val mission =
                missions.save(
                    SponsorMission(
                        campaign = campaign,
                        template = MissionTemplate.BRAND_QUIZ,
                        status = SponsorMissionStatus.ACTIVE,
                        rewardType = MissionRewardType.PROMO_CODE,
                        rewardAmount = BigDecimal.ZERO,
                        totalBudget = BigDecimal.ZERO,
                    ),
                )

            quizzes.save(
                SponsorQuiz(
                    mission = mission,
                    status = SponsorQuizStatus.PENDING_REVIEW,
                    title = "Which city is Nordwing from? ($name)",
                ),
            )
        }
    }

    @Test
    fun `a pending quiz arrives with the brand that wrote it`() {
        val pending = quizzes.findPendingWithBrand(SponsorQuizStatus.PENDING_REVIEW)

        assertThat(pending).hasSize(3)

        assertThatCode {
            pending.forEach {
                val brand = it.mission.campaign.sponsor

                assertThat(brand.slug).isEqualTo("nordwing")
                assertThat(brand.name).isEqualTo("NORDWING")
            }
        }.describedAs("the brand chain, with the session closed").doesNotThrowAnyException()
    }

    @Test
    fun `a status nobody is waiting on comes back empty`() {
        assertThat(quizzes.findPendingWithBrand(SponsorQuizStatus.APPROVED)).isEmpty()
    }
}
