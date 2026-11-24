package com.playchess2earn.chess.promotion

import com.playchess2earn.chess.MutableClock
import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.analysis.AnalysisCreditAccountRepository
import com.playchess2earn.chess.analysis.AnalysisCreditEntryKind
import com.playchess2earn.chess.analysis.AnalysisCreditEntryRepository
import com.playchess2earn.chess.analysis.AnalysisCreditProperties
import com.playchess2earn.chess.analysis.AnalysisCreditService
import com.playchess2earn.chess.analysis.AnalysisUnlockRepository
import com.playchess2earn.chess.analysis.AnthropicProperties
import com.playchess2earn.chess.analysis.GameAnalysisRepository
import com.playchess2earn.chess.collusion.CollusionFinding
import com.playchess2earn.chess.collusion.CollusionFindingType
import com.playchess2earn.chess.collusion.CollusionPeerRepository
import com.playchess2earn.chess.collusion.CollusionPeerService
import com.playchess2earn.chess.money.BalanceTransactionRepository
import com.playchess2earn.chess.money.BalanceTxType
import com.playchess2earn.chess.money.BonusGrantRepository
import com.playchess2earn.chess.money.BonusGrantStatus
import com.playchess2earn.chess.money.BonusService
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.money.BonusWagerRepository
import com.playchess2earn.chess.money.MoneyProperties
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.money.UserBalanceRepository
import com.playchess2earn.chess.promotion.PromotionFixtures.ADVANCE
import com.playchess2earn.chess.promotion.PromotionFixtures.CAPTURE
import com.playchess2earn.chess.promotion.PromotionFixtures.GIFT
import com.playchess2earn.chess.settings.UserSettings
import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.CodedApiException
import com.playchess2earn.chess.shared.geo.CountryResolver
import com.playchess2earn.chess.shared.geo.GeoGuard
import com.playchess2earn.chess.shared.geo.GeoPolicy
import com.playchess2earn.chess.shared.geo.GeoProperties
import com.playchess2earn.chess.shared.responsible.ResponsibleBreakKind
import com.playchess2earn.chess.shared.responsible.ResponsibleBreakSnapshot
import com.playchess2earn.chess.shared.responsible.ResponsibleDepositHeadroom
import com.playchess2earn.chess.shared.responsible.ResponsiblePlayPort
import com.playchess2earn.chess.shared.responsible.ResponsibleRefusal
import com.playchess2earn.chess.user.AccountLockProvider
import com.playchess2earn.chess.user.AccountLockSnapshot
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.mockito.Mockito.mock
import org.springframework.http.HttpStatus
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.web.context.request.RequestContextHolder
import org.springframework.web.context.request.ServletRequestAttributes
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import java.util.Date

/**
 * The draw end to end against Postgres (EG-815): eligibility read off real
 * rounds, pawns spent under the participant lock, steps rolled from a scripted
 * random, prizes issued under the campaign lock into the bonus balance.
 */
class PromotionServiceTest : PostgresRepositoryTest() {
    @Autowired private lateinit var campaigns: PromotionCampaignRepository

    @Autowired private lateinit var participants: PromotionParticipantRepository

    @Autowired private lateinit var attempts: PromotionAttemptRepository

    @Autowired private lateinit var steps: PromotionStepRepository

    @Autowired private lateinit var prizes: PromotionPrizeRepository

    @Autowired private lateinit var rounds: PromotionRoundRepository

    @Autowired private lateinit var peers: CollusionPeerRepository

    @Autowired private lateinit var grants: BonusGrantRepository

    @Autowired private lateinit var wagers: BonusWagerRepository

    @Autowired private lateinit var balances: UserBalanceRepository

    @Autowired private lateinit var ledger: BalanceTransactionRepository

    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var entityManager: EntityManager

    @Autowired private lateinit var creditAccounts: AnalysisCreditAccountRepository

    @Autowired private lateinit var creditEntries: AnalysisCreditEntryRepository

    @Autowired private lateinit var unlocks: AnalysisUnlockRepository

    private val start = Instant.parse("2026-11-16T00:00:00Z")
    private val clock = MutableClock(start.plus(Duration.ofDays(3)))

    private var locked = false
    private var breakKind: ResponsibleBreakKind? = null
    private var country: String? = "DE"
    private var geoBlocked = emptySet<String>()

    private lateinit var player: User
    private lateinit var opponents: List<User>
    private lateinit var board: PromotionRoundFixture

    private fun service(vararg rolls: Int): PromotionService = service(ScriptedRandom(*rolls))

    private fun service(random: ScriptedRandom): PromotionService {
        val moneyService = MoneyService(balances, ledger, MoneyProperties(enforce = true))
        val bonusService = BonusService(grants, wagers, moneyService, users, clock)
        val resolver =
            object : CountryResolver {
                override fun countryOf(ip: String?): String? = country
            }
        val gate =
            PromotionGate(
                accountLockProvider =
                    object : AccountLockProvider {
                        override fun lockFor(userId: Long): AccountLockSnapshot? =
                            if (locked) AccountLockSnapshot(reason = "test", caseId = null, lockedAt = Date(), lockedUntil = null) else null
                    },
                responsiblePlayPort = responsiblePort(),
                geoGuard = GeoGuard(resolver, GeoPolicy(GeoProperties(enabled = true, blocked = geoBlocked))),
                countryResolver = resolver,
            )

        return PromotionService(
            campaignRepository = campaigns,
            participantRepository = participants,
            attemptRepository = attempts,
            stepRepository = steps,
            prizeRepository = prizes,
            roundRepository = rounds,
            collusionPeerService = CollusionPeerService(peers),
            prizeService = PromotionPrizeService(campaigns, prizes, bonusService, credits(moneyService), clock),
            gate = gate,
            random = random,
            clock = clock,
        )
    }

    private fun credits(moneyService: MoneyService) =
        AnalysisCreditService(
            properties = AnalysisCreditProperties(),
            accountRepository = creditAccounts,
            entryRepository = creditEntries,
            unlockRepository = unlocks,
            moneyService = moneyService,
            userRepository = users,
            accountLockProvider = mock(AccountLockProvider::class.java),
            responsiblePlayPort = mock(ResponsiblePlayPort::class.java),
            gameRepository = mock(GameRepository::class.java),
            gameAnalysisRepository = mock(GameAnalysisRepository::class.java),
            anthropic = AnthropicProperties(),
            geoGuard = mock(GeoGuard::class.java),
        )

    private fun responsiblePort(): ResponsiblePlayPort =
        object : ResponsiblePlayPort {
            override fun stakeRefusal(
                userId: Long,
                betUsd: BigDecimal,
            ): ResponsibleRefusal? = null

            override fun depositRefusal(
                userId: Long,
                amountUsd: BigDecimal,
                alreadyPromisedUsd: BigDecimal,
            ): ResponsibleRefusal? = null

            override fun purchaseRefusal(userId: Long): ResponsibleRefusal? = null

            override fun breakFor(userId: Long): ResponsibleBreakSnapshot? =
                breakKind?.let { ResponsibleBreakSnapshot(kind = it, startedAt = Date(), endsAt = null, reopenEffectiveAt = null) }

            override fun bindingDepositHeadroom(userId: Long): ResponsibleDepositHeadroom? = null
        }

    @BeforeEach
    fun setUp() {
        player = users.save(user("pawnpusher"))
        opponents = (1..4).map { users.save(user("rival$it")) }
        board = PromotionRoundFixture(entityManager)

        val request = MockHttpServletRequest().apply { remoteAddr = "203.0.113.7" }

        RequestContextHolder.setRequestAttributes(ServletRequestAttributes(request))
    }

    @AfterEach
    fun tearDown() {
        RequestContextHolder.resetRequestAttributes()
    }

    private fun user(
        nickname: String,
        roles: List<UserRole> = listOf(UserRole.USER),
    ) = User(email = "$nickname@example.com", nickname = nickname, roles = roles)

    private fun campaign(
        minGames: Int = 2,
        attemptsRule: AttemptsRule = AttemptsRule(pawnsOnEligibility = 2, dailyCap = 5),
        prizeTable: List<TierPrize> = PromotionFixtures.prizes,
        budget: String = "100.00",
        wagering: Int = 5,
        status: PromotionStatus = PromotionStatus.ACTIVE,
        allowed: String = "",
        blocked: String = "",
        pawn: PawnPromotionConfig = PromotionFixtures.pawn,
    ): PromotionCampaign =
        campaigns.saveAndFlush(
            PromotionCampaign(
                name = "Pawn Promotion week",
                status = status,
                startsAt = start,
                endsAt = start.plus(Duration.ofDays(7)),
                eligibilityJson = PromotionRuleCodec.write(EligibilityRule(minGames = minGames)),
                attemptsJson = PromotionRuleCodec.write(attemptsRule),
                prizesJson = PromotionRuleCodec.write(prizeTable),
                mechanicJson = PromotionRuleCodec.write(pawn),
                budgetUsd = BigDecimal(budget),
                wageringMultiplier = wagering,
                allowedCountries = allowed,
                blockedCountries = blocked,
            ),
        )

    /** [count] finished casual boards for [player] inside the period, one opponent each in turn. */
    private fun played(
        count: Int,
        against: (Int) -> User = { opponents[it % opponents.size] },
    ) {
        (0 until count).forEach { index ->
            board.board(
                gameId = "p${System.nanoTime()}$index",
                white = player,
                black = against(index),
                endedAt = start.plus(Duration.ofHours(index + 1L)),
            )
        }
    }

    /** Plays [rolls] out from a fresh pawn and returns the attempt id. */
    private fun startAndStep(
        promotion: PromotionCampaign,
        vararg rolls: Int,
    ): Long {
        val service = service(*rolls)
        val campaignId = promotion.id!!
        val attempt = service.start(campaignId, player, "a-${System.nanoTime()}")
        var stepNumber = 0

        while (service.attempt(campaignId, attempt.id, player.id!!).status == PromotionAttemptStatus.IN_PROGRESS.name) {
            service.step(campaignId, attempt.id, player, "s${stepNumber++}")
        }

        return attempt.id
    }

    private fun refusal(block: () -> Unit): CodedApiException =
        (runCatching(block).exceptionOrNull() as? CodedApiException)
            ?: throw AssertionError("expected a coded refusal")

    // --------------------------------------------------------------- eligibility

    @Test
    fun `progress counts the finished rounds in the period and says why the others did not count`() {
        val promotion = campaign(minGames = 3)

        played(2)
        board.board("annulled", player, opponents[0], start.plus(Duration.ofHours(30)), annulledByCaseId = 9L)
        board.board("before", player, opponents[0], start.minus(Duration.ofHours(1)))

        val progress = service().progress(promotion.id!!, player.id!!)

        assertThat(progress.counted).isEqualTo(2)
        assertThat(progress.required).isEqualTo(3)
        assertThat(progress.eligible).isFalse()
        assertThat(progress.excluded).containsExactlyEntriesOf(mapOf("ANNULLED" to 1))
        assertThat(progress.pawnsAvailable).isZero()
        assertThat(progress.gamesToNextPawn).isEqualTo(1)
    }

    @Test
    fun `games against the service account and against a win-trading partner do not count`() {
        val promotion = campaign(minGames = 2)
        val canary = users.save(user("canary", listOf(UserRole.USER, UserRole.SERVICE)))
        val partner = opponents[1]

        entityManager.persist(
            CollusionFinding(type = CollusionFindingType.WIN_TRADING_PAIR, userAId = player.id, userBId = partner.id),
        )
        played(3) { listOf(canary, partner, opponents[2])[it] }

        val progress = service().progress(promotion.id!!, player.id!!)

        assertThat(progress.counted).isEqualTo(1)
        assertThat(progress.excluded).containsEntry("SERVICE_OPPONENT", 1).containsEntry("LINKED_OPPONENT", 1)
        assertThat(progress.eligible).isFalse()
    }

    @Test
    fun `a player short of the requirement cannot start an attempt`() {
        val promotion = campaign(minGames = 5)

        played(4)

        val refused = refusal { service(ADVANCE).start(promotion.id!!, player, "a1") }

        assertThat(refused.code).isEqualTo(ApiErrorCode.PROMO_NOT_ELIGIBLE)
        assertThat(attempts.count()).isZero()
    }

    // ------------------------------------------------------------------ attempts

    @Test
    fun `an eligible player spends one pawn per attempt, and a retried start spends none`() {
        val promotion = campaign()

        played(2)

        val service = service(CAPTURE)
        val first = service.start(promotion.id!!, player, "a1")
        val again = service.start(promotion.id!!, player, "a1")

        assertThat(again.id).isEqualTo(first.id)
        assertThat(participants.findByCampaignIdAndUserId(promotion.id!!, player.id!!)!!.attemptsUsed).isEqualTo(1)
        assertThat(service.progress(promotion.id!!, player.id!!).pawnsAvailable).isEqualTo(1)
    }

    @Test
    fun `a start while a pawn is still on the board hands that pawn back`() {
        val promotion = campaign()

        played(2)

        val service = service()
        val first = service.start(promotion.id!!, player, "a1")
        val second = service.start(promotion.id!!, player, "a2")

        assertThat(second.id).isEqualTo(first.id)
        assertThat(participants.findByCampaignIdAndUserId(promotion.id!!, player.id!!)!!.attemptsUsed).isEqualTo(1)
    }

    @Test
    fun `with every pawn spent the next start is refused`() {
        val promotion = campaign(attemptsRule = AttemptsRule(pawnsOnEligibility = 1))

        played(2)

        startAndStep(promotion, CAPTURE)
        val refused = refusal { service().start(promotion.id!!, player, "next") }

        assertThat(refused.code).isEqualTo(ApiErrorCode.PROMO_NO_PAWNS)
    }

    @Test
    fun `the daily cap stops a start until midnight UTC`() {
        val promotion = campaign(attemptsRule = AttemptsRule(pawnsOnEligibility = 5, dailyCap = 1))

        played(2)

        startAndStep(promotion, CAPTURE)

        assertThat(refusal { service().start(promotion.id!!, player, "next") }.code).isEqualTo(ApiErrorCode.PROMO_DAILY_CAP)

        clock.advance(Duration.ofDays(1))

        assertThat(service().start(promotion.id!!, player, "tomorrow").status).isEqualTo("IN_PROGRESS")
    }

    @Test
    fun `a draft, a closed campaign and one outside its period take no attempt`() {
        played(2)

        assertThat(refusal { service().start(campaign(status = PromotionStatus.CLOSED).id!!, player, "a") }.code)
            .isEqualTo(ApiErrorCode.PROMO_NOT_LIVE)
        assertThat(refusal { service().start(campaign(status = PromotionStatus.DRAFT).id!!, player, "b") }.code)
            .isEqualTo(ApiErrorCode.PROMO_NOT_LIVE)

        val promotion = campaign()

        clock.advance(Duration.ofDays(30))

        assertThat(refusal { service().start(promotion.id!!, player, "c") }.code).isEqualTo(ApiErrorCode.PROMO_NOT_LIVE)
    }

    // --------------------------------------------------------------------- steps

    @Test
    fun `each step is rolled by the server and written down with its roll`() {
        val promotion = campaign()

        played(2)

        val attemptId = startAndStep(promotion, ADVANCE, GIFT, CAPTURE)
        val written = steps.findAllByAttemptIdOrderByStepNumberAsc(attemptId)

        assertThat(written.map { it.stepNumber }).containsExactly(1, 2, 3)
        assertThat(written.map { it.roll }).containsExactly(ADVANCE, GIFT, CAPTURE)
        assertThat(written.map { it.outcome }).containsExactly(
            PromotionStepOutcome.ADVANCE,
            PromotionStepOutcome.GIFT,
            PromotionStepOutcome.CAPTURED,
        )
        assertThat(written.map { it.fromRank }).containsExactly(2, 3, 4)

        val attempt = attempts.findById(attemptId).get()

        assertThat(attempt.status).isEqualTo(PromotionAttemptStatus.CAPTURED)
        assertThat(attempt.rank).isEqualTo(4)
        assertThat(prizes.findAllByAttemptId(attemptId).map { it.tier }).containsExactly(PrizeTier.GIFT)
    }

    @Test
    fun `a retried step hands back the same result and rolls nothing`() {
        val promotion = campaign()

        played(2)

        val random = ScriptedRandom(ADVANCE)
        val service = service(random)
        val attempt = service.start(promotion.id!!, player, "a1")

        val first = service.step(promotion.id!!, attempt.id, player, "s1")
        val retried = service.step(promotion.id!!, attempt.id, player, "s1")

        assertThat(retried.step).isEqualTo(first.step)
        assertThat(retried.attempt.rank).isEqualTo(3)
        assertThat(random.remaining).isZero()
        assertThat(steps.findAllByAttemptIdOrderByStepNumberAsc(attempt.id)).hasSize(1)
    }

    @Test
    fun `a pawn that reached the eighth rank is promoted to the piece the second roll picks and is paid as a bonus`() {
        val promotion = campaign()

        played(2)

        // Five plain advances, a sixth onto the eighth rank, then a piece roll of 60: a bishop.
        val attemptId = startAndStep(promotion, ADVANCE, ADVANCE, ADVANCE, ADVANCE, ADVANCE, ADVANCE, 60)
        val attempt = attempts.findById(attemptId).get()
        val prize = prizes.findAllByAttemptId(attemptId).single()

        assertThat(attempt.status).isEqualTo(PromotionAttemptStatus.PROMOTED)
        assertThat(attempt.promotedTier).isEqualTo(PrizeTier.BISHOP)
        assertThat(prize.kind).isEqualTo(PrizeKind.CASH)
        assertThat(prize.paidAmountUsd).isEqualByComparingTo("2.00")

        val grant = grants.findById(prize.bonusGrantId!!).get()

        assertThat(grant.status).isEqualTo(BonusGrantStatus.ACTIVE)
        assertThat(grant.wageringRequired).isEqualByComparingTo("10.00")
        assertThat(grant.expiresAt).isEqualTo(clock.now.plus(Duration.ofDays(30)))
        assertThat(campaigns.findById(promotion.id!!).get().budgetUsedUsd).isEqualByComparingTo("2.00")
        // Held, not available: no ledger row until the wagering is met.
        assertThat(ledger.findAll().filter { it.type == BalanceTxType.PROMO_BONUS }).isEmpty()
    }

    @Test
    fun `a finished attempt takes no further step`() {
        val promotion = campaign()

        played(2)

        val attemptId = startAndStep(promotion, CAPTURE)

        assertThat(refusal { service(ADVANCE).step(promotion.id!!, attemptId, player, "late") }.code)
            .isEqualTo(ApiErrorCode.PROMO_ATTEMPT_FINISHED)
    }

    @Test
    fun `somebody else's attempt is not found`() {
        val promotion = campaign()

        played(2)

        val attempt = service().start(promotion.id!!, player, "a1")
        val stranger = users.save(user("stranger"))

        assertThatThrownBy { service(ADVANCE).step(promotion.id!!, attempt.id, stranger, "s1") }
            .hasMessageContaining("No such attempt")
    }

    // ------------------------------------------------------- caps and budget

    @Test
    fun `a tier whose issue cap is reached and that names no fallback credits pays a trophy instead of cash`() {
        val promotion = campaign(prizeTable = PromotionFixtures.prizes.map { if (it.tier == PrizeTier.KING) it.copy(issueCap = 0) else it })

        played(2)

        val attemptId = startAndStep(promotion, ADVANCE, ADVANCE, ADVANCE, ADVANCE, ADVANCE, ADVANCE, 99)
        val prize = prizes.findAllByAttemptId(attemptId).single()

        assertThat(prize.tier).isEqualTo(PrizeTier.KING)
        assertThat(prize.kind).isEqualTo(PrizeKind.TROPHY)
        assertThat(prize.fallbackReason).isEqualTo(PrizeFallbackReason.TIER_CAP)
        assertThat(prize.paidAmountUsd).isEqualByComparingTo("0")
        assertThat(prize.configuredAmountUsd).isEqualByComparingTo("500.00")
        assertThat(prize.bonusGrantId).isNull()
        assertThat(grants.count()).isZero()
    }

    @Test
    fun `a capped tier with fallback credits pays AI analysis credits instead of cash, once per prize`() {
        val promotion =
            campaign(
                prizeTable =
                    PromotionFixtures.prizes.map {
                        if (it.tier == PrizeTier.KING) it.copy(issueCap = 0, fallbackCredits = 20) else it
                    },
            )

        played(2)

        val attemptId = startAndStep(promotion, ADVANCE, ADVANCE, ADVANCE, ADVANCE, ADVANCE, ADVANCE, 99)
        val prize = prizes.findAllByAttemptId(attemptId).single()

        assertThat(prize.kind).isEqualTo(PrizeKind.AI_CREDITS)
        assertThat(prize.credits).isEqualTo(20)
        assertThat(prize.fallbackReason).isEqualTo(PrizeFallbackReason.TIER_CAP)
        assertThat(prize.paidAmountUsd).isEqualByComparingTo("0")
        assertThat(grants.count()).isZero()
        // The welcome credit, and the twenty the king paid.
        assertThat(creditAccounts.balanceOf(player.id!!)).isEqualTo(21)

        val promo = creditEntries.findByUserIdAndIdempotencyKey(player.id!!, "PromotionPrize:${prize.id}")!!

        assertThat(promo.kind).isEqualTo(AnalysisCreditEntryKind.PROMO)
        assertThat(promo.credits).isEqualTo(20)
    }

    @Test
    fun `a gift past the budget pays its fallback credits`() {
        val promotion =
            campaign(
                budget = "0.50",
                prizeTable = PromotionFixtures.prizes.map { if (it.tier == PrizeTier.GIFT) it.copy(fallbackCredits = 1) else it },
            )

        played(2)

        val attemptId = startAndStep(promotion, GIFT, GIFT, CAPTURE)
        val issued = prizes.findAllByAttemptId(attemptId).sortedBy { it.id }

        assertThat(issued.map { it.kind }).containsExactly(PrizeKind.CASH, PrizeKind.AI_CREDITS)
        assertThat(issued.last().fallbackReason).isEqualTo(PrizeFallbackReason.BUDGET_EXHAUSTED)
        assertThat(creditAccounts.balanceOf(player.id!!)).isEqualTo(2)
    }

    @Test
    fun `once the budget cannot cover a prize the cash tier falls back to a trophy and spends nothing`() {
        val promotion = campaign(budget = "1.20", attemptsRule = AttemptsRule(pawnsOnEligibility = 3))

        played(2)

        // A gift of 0.50 fits, a second fits, a third would pass 1.20.
        val attemptId = startAndStep(promotion, GIFT, GIFT, GIFT, CAPTURE)
        val issued = prizes.findAllByAttemptId(attemptId).sortedBy { it.id }

        assertThat(issued.map { it.kind }).containsExactly(PrizeKind.CASH, PrizeKind.CASH, PrizeKind.TROPHY)
        assertThat(issued.last().fallbackReason).isEqualTo(PrizeFallbackReason.BUDGET_EXHAUSTED)
        assertThat(campaigns.findById(promotion.id!!).get().budgetUsedUsd).isEqualByComparingTo("1.00")
    }

    @Test
    fun `a gift on the step that promotes is paid with the piece, and the budget counts both`() {
        val promotion = campaign()

        played(2)

        val attemptId = startAndStep(promotion, ADVANCE, ADVANCE, ADVANCE, ADVANCE, ADVANCE, GIFT, 0)

        assertThat(prizes.findAllByAttemptId(attemptId).map { it.tier }).containsExactlyInAnyOrder(PrizeTier.GIFT, PrizeTier.KNIGHT)
        assertThat(campaigns.findById(promotion.id!!).get().budgetUsedUsd).isEqualByComparingTo("1.50")
        assertThat(grants.count()).isEqualTo(2)
    }

    @Test
    fun `a campaign without wagering pays its cash straight to the withdrawable balance`() {
        val promotion = campaign(wagering = 0)

        played(2)

        startAndStep(promotion, GIFT, CAPTURE)

        val row = ledger.findAll().single { it.type == BalanceTxType.PROMO_BONUS }

        assertThat(row.amount).isEqualByComparingTo("0.50")
        assertThat(balances.findByUserIdAndCurrency(player.id!!, "USD")!!.availableAmount).isEqualByComparingTo("0.50")
    }

    // ---------------------------------------------------------------------- gates

    @Test
    fun `a locked account takes no part`() {
        val promotion = campaign()

        played(2)
        locked = true

        assertThatThrownBy { service().start(promotion.id!!, player, "a1") }
            .hasFieldOrPropertyWithValue("statusCode", HttpStatus.LOCKED)
    }

    @Test
    fun `a responsible-play timeout or self-exclusion blocks taking part`() {
        val promotion = campaign()

        played(2)

        breakKind = ResponsibleBreakKind.TIMEOUT
        assertThat(refusal { service().start(promotion.id!!, player, "a1") }.code).isEqualTo(ApiErrorCode.RG_TIMEOUT_ACTIVE)

        breakKind = ResponsibleBreakKind.SELF_EXCLUSION
        assertThat(refusal { service().start(promotion.id!!, player, "a1") }.code).isEqualTo(ApiErrorCode.RG_SELF_EXCLUDED)
    }

    @Test
    fun `a break that starts mid-attempt stops the next step too`() {
        val promotion = campaign()

        played(2)

        val attempt = service().start(promotion.id!!, player, "a1")

        breakKind = ResponsibleBreakKind.SELF_EXCLUSION

        assertThat(refusal { service(ADVANCE).step(promotion.id!!, attempt.id, player, "s1") }.code)
            .isEqualTo(ApiErrorCode.RG_SELF_EXCLUDED)
    }

    @Test
    fun `the platform's real-money region rule blocks taking part`() {
        val promotion = campaign()

        played(2)
        geoBlocked = setOf("DE")

        assertThat(refusal { service().start(promotion.id!!, player, "a1") }.code).isEqualTo(ApiErrorCode.GEO_BLOCKED)
    }

    @Test
    fun `the campaign's own country lists block taking part where the platform would allow it`() {
        played(2)

        val blocked = campaign(blocked = "DE")
        val elsewhere = campaign(allowed = "FR,ES")
        val here = campaign(allowed = "DE")

        assertThat(refusal { service().start(blocked.id!!, player, "a1") }.code).isEqualTo(ApiErrorCode.PROMO_REGION_EXCLUDED)
        assertThat(refusal { service().start(elsewhere.id!!, player, "a2") }.code).isEqualTo(ApiErrorCode.PROMO_REGION_EXCLUDED)
        assertThat(service().start(here.id!!, player, "a3").status).isEqualTo("IN_PROGRESS")

        country = null

        assertThat(refusal { service().start(campaign(allowed = "DE").id!!, player, "a4") }.code)
            .isEqualTo(ApiErrorCode.PROMO_REGION_EXCLUDED)
    }

    @Test
    fun `a service account takes no part`() {
        val promotion = campaign()
        val canary = users.save(user("canary2", listOf(UserRole.USER, UserRole.SERVICE)))

        assertThatThrownBy { service().start(promotion.id!!, canary, "a1") }
            .hasFieldOrPropertyWithValue("statusCode", HttpStatus.FORBIDDEN)
    }

    // ------------------------------------------------------------- public views

    @Test
    fun `the list shows live campaigns only, with progress for a signed-in player and none for a guest`() {
        val live = campaign()
        campaign(status = PromotionStatus.DRAFT)
        campaign(status = PromotionStatus.CLOSED)

        played(1)

        val guest = service().liveCampaigns(null)
        val mine = service().liveCampaigns(player.id)

        assertThat(guest.map { it.id }).containsExactly(live.id!!)
        assertThat(guest.single().progress).isNull()
        assertThat(mine.single().progress!!.counted).isEqualTo(1)
    }

    @Test
    fun `a campaign page publishes its odds and the recent promotions, masking a winner who has not opted in to being named`() {
        val promotion = campaign()

        played(2)

        startAndStep(promotion, ADVANCE, ADVANCE, ADVANCE, ADVANCE, ADVANCE, ADVANCE, 0)
        val detail = service().detail(promotion.id!!, null)

        assertThat(detail.odds.promotion).isGreaterThan(0.0)
        assertThat(detail.odds.tiers.map { it.tier }).contains(PrizeTier.KING)
        assertThat(detail.winners.single().nickname).isEqualTo("pa***r")
        assertThat(detail.winners.single().masked).isTrue()
        assertThat(detail.winners.single().tier).isEqualTo("KNIGHT")
        assertThat(detail.winners.single().amountUsd).isEqualByComparingTo("1.00")

        entityManager.persist(UserSettings(userId = player.id!!, showInPromoWinners = true))
        entityManager.flush()

        val named = service().detail(promotion.id!!, null).winners.single()

        assertThat(named.nickname).isEqualTo("pawnpusher")
        assertThat(named.masked).isFalse()
    }

    @Test
    fun `a draft has no public page`() {
        val draft = campaign(status = PromotionStatus.DRAFT)

        assertThatThrownBy { service().detail(draft.id!!, null) }.hasMessageContaining("No such promotion")
    }
}
