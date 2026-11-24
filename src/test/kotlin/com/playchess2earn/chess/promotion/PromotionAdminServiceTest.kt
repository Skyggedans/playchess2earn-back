package com.playchess2earn.chess.promotion

import com.playchess2earn.chess.MutableClock
import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.promotion.dto.PromotionCampaignRequest
import com.playchess2earn.chess.shared.exception.ApiException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpStatus
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant

/** Writing, publishing and closing a campaign, and what its stats say (EG-815). */
class PromotionAdminServiceTest : PostgresRepositoryTest() {
    @Autowired private lateinit var campaigns: PromotionCampaignRepository

    @Autowired private lateinit var participants: PromotionParticipantRepository

    @Autowired private lateinit var attempts: PromotionAttemptRepository

    @Autowired private lateinit var prizes: PromotionPrizeRepository

    private val now = Instant.parse("2026-11-15T09:00:00Z")
    private val clock = MutableClock(now)

    private val service by lazy { PromotionAdminService(campaigns, participants, attempts, prizes, clock) }

    private fun request(
        name: String = "Pawn Promotion week",
        prizeTable: List<TierPrize> = PromotionFixtures.prizes,
        budget: String = "250.00",
        pawn: PawnPromotionConfig? = PromotionFixtures.pawn,
        endsAt: Instant = now.plus(Duration.ofDays(8)),
        allowed: List<String> = emptyList(),
    ) = PromotionCampaignRequest(
        name = name,
        description = "Play 50 games this week and push a pawn to promotion",
        startsAt = now.plus(Duration.ofDays(1)).toEpochMilli(),
        endsAt = endsAt.toEpochMilli(),
        eligibility = EligibilityRule(minGames = 50, minMoves = 10, minDistinctOpponents = 5),
        attempts = AttemptsRule(pawnsOnEligibility = 3, extraPawns = 1, extraEveryGames = 10, dailyCap = 3, campaignCap = 10),
        prizes = prizeTable,
        pawnPromotion = pawn,
        budgetUsd = BigDecimal(budget),
        wageringMultiplier = 5,
        allowedCountries = allowed,
    )

    private fun badRequest(block: () -> Unit): String {
        val failure = runCatching(block).exceptionOrNull() as ApiException

        assertThat(failure.statusCode).isEqualTo(HttpStatus.BAD_REQUEST)

        return failure.reason!!
    }

    @Test
    fun `a created campaign is a draft carrying its rules and its published odds`() {
        val created = service.create(request(allowed = listOf("de", " fr ")), adminId = 1L)

        assertThat(created.status).isEqualTo("DRAFT")
        assertThat(created.eligibility.minGames).isEqualTo(50)
        assertThat(created.attempts.extraEveryGames).isEqualTo(10)
        assertThat(created.pawnPromotion.steps).hasSize(6)
        assertThat(created.allowedCountries).containsExactly("DE", "FR")
        assertThat(created.odds.promotion).isGreaterThan(0.0)
        assertThat(created.bonusExpiryDays).isEqualTo(30)
    }

    @Test
    fun `a draft is edited, published and closed, and a published one is never edited again`() {
        val id = service.create(request(), adminId = 1L).id

        assertThat(service.update(id, request(name = "Renamed")).name).isEqualTo("Renamed")
        assertThat(service.activate(id).status).isEqualTo("ACTIVE")

        val edit = runCatching { service.update(id, request(name = "Sneaky odds")) }.exceptionOrNull() as ApiException

        assertThat(edit.statusCode).isEqualTo(HttpStatus.CONFLICT)
        assertThat(service.close(id).status).isEqualTo("CLOSED")
        assertThat(service.close(id).closedAt).isNotNull()
    }

    @Test
    fun `a broken campaign is refused whole with what is wrong with it`() {
        assertThat(badRequest { service.create(request(name = " "), 1L) }).isEqualTo("A promotion needs a name")
        assertThat(badRequest { service.create(request(endsAt = now), 1L) }).isEqualTo("A promotion must end after it starts")
        assertThat(badRequest { service.create(request(pawn = null), 1L) })
            .isEqualTo("A Pawn Promotion campaign needs pawnPromotion")
        assertThat(badRequest { service.create(request(budget = "0"), 1L) }).isEqualTo("A promotion paying cash needs a budget")
        assertThat(badRequest { service.create(request(allowed = listOf("Germany")), 1L) })
            .isEqualTo("Germany is not an ISO country code")
        assertThat(badRequest { service.create(request(prizeTable = PromotionFixtures.prizes.filter { it.tier != PrizeTier.KING }), 1L) })
            .isEqualTo("KING can be promoted to but has no prize line")
        assertThat(badRequest { service.create(request(prizeTable = PromotionFixtures.prizes.filter { it.tier != PrizeTier.GIFT }), 1L) })
            .isEqualTo("Steps give gifts but there is no GIFT prize line")

        val overfull = PromotionFixtures.pawn.copy(steps = List(6) { StepOdds(captureBps = 9_000, giftBps = 2_000) })

        assertThat(badRequest { service.create(request(pawn = overfull), 1L) }).isEqualTo("step 0: captureBps + giftBps cannot pass 10000")
        assertThat(badRequest { service.create(request().copy(bonusExpiryDays = 0), 1L) })
            .isEqualTo("bonusExpiryDays must be between 1 and 365")
        assertThat(badRequest { service.create(request(prizeTable = listOf(TierPrize(PrizeTier.GIFT, PrizeKind.AI_CREDITS))), 1L) })
            .isEqualTo("GIFT: a tier pays CASH or TROPHY; credits are its fallbackCredits")
        assertThat(campaigns.count()).isZero()
    }

    @Test
    fun `a campaign that has already ended cannot be published`() {
        val id = service.create(request(), adminId = 1L).id

        clock.advance(Duration.ofDays(30))

        assertThatThrownBy { service.activate(id) }.hasMessageContaining("This promotion has already ended")
    }

    @Test
    fun `the stats say what each tier issued, what fell back, and how much budget is left`() {
        val id = service.create(request(), adminId = 1L).id

        prizes.saveAll(
            listOf(
                PromotionPrize(
                    campaignId = id,
                    attemptId = 1,
                    stepId = 1,
                    userId = 5,
                    tier = PrizeTier.KNIGHT,
                    kind = PrizeKind.CASH,
                    paidAmountUsd = BigDecimal("1.00"),
                ),
                PromotionPrize(
                    campaignId = id,
                    attemptId = 2,
                    stepId = 2,
                    userId = 6,
                    tier = PrizeTier.KNIGHT,
                    kind = PrizeKind.CASH,
                    paidAmountUsd = BigDecimal("1.00"),
                ),
                PromotionPrize(
                    campaignId = id,
                    attemptId = 3,
                    stepId = 3,
                    userId = 7,
                    tier = PrizeTier.KING,
                    kind = PrizeKind.TROPHY,
                    configuredAmountUsd = BigDecimal("500.00"),
                    fallbackReason = PrizeFallbackReason.BUDGET_EXHAUSTED,
                ),
                PromotionPrize(
                    campaignId = id,
                    attemptId = 4,
                    stepId = 4,
                    userId = 8,
                    tier = PrizeTier.KING,
                    kind = PrizeKind.AI_CREDITS,
                    configuredAmountUsd = BigDecimal("500.00"),
                    fallbackReason = PrizeFallbackReason.TIER_CAP,
                    credits = 20,
                ),
            ),
        )
        campaigns.save(campaigns.findById(id).get().copy(budgetUsedUsd = BigDecimal("2.00")))

        val stats = service.stats(id)
        val knight = stats.tiers.single { it.tier == "KNIGHT" }
        val king = stats.tiers.single { it.tier == "KING" }

        assertThat(knight.issuedCash).isEqualTo(2)
        assertThat(knight.paidUsd).isEqualByComparingTo("2.00")
        assertThat(king.issuedTrophy).isEqualTo(1)
        assertThat(king.issuedCredits).isEqualTo(1)
        assertThat(king.creditsGranted).isEqualTo(20)
        assertThat(king.fallbacks).isEqualTo(2)
        assertThat(king.issueCap).isEqualTo(1)
        assertThat(stats.budgetLeftUsd).isEqualByComparingTo("248.00")
    }
}
