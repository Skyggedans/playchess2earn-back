package com.playchess2earn.chess.tribunal

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.chat.ChatModerationService
import com.playchess2earn.chess.game.Game
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.game.GameRound
import com.playchess2earn.chess.game.GameSide
import com.playchess2earn.chess.game.GameStatus
import com.playchess2earn.chess.game.RoundAnnulmentService
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.money.BalanceTransactionRepository
import com.playchess2earn.chess.money.BalanceTxType
import com.playchess2earn.chess.money.FairPlayRefundRepository
import com.playchess2earn.chess.money.MoneyProperties
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.money.UserBalanceRepository
import com.playchess2earn.chess.rating.RatingHistoryRepository
import com.playchess2earn.chess.rating.RatingService
import com.playchess2earn.chess.rating.UserRatingRepository
import com.playchess2earn.chess.reputation.AccountLockService
import com.playchess2earn.chess.reputation.ChatMuteService
import com.playchess2earn.chess.reputation.ReputationEventRepository
import com.playchess2earn.chess.reputation.ReputationService
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.ApplicationEventPublisher
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import java.util.Date

/**
 * The fine pool, through the real verdict and the real overturn (EG-667).
 *
 * The screen promises a moderator "a share of confirmed-case fines" and the
 * mockup prints the figure; until this test's subject existed, a guilty verdict
 * clawed back exactly what it paid the victim and the panel was paid nothing.
 *
 * Against Postgres with money enforced, because that is the only place the
 * arithmetic is real: the accused beat the victim for [STAKE] with [RAKE]
 * taken, the panel convicts — which repays the victim in full first and fines
 * the accused out of what is left — and then a fresh panel overturns it.
 */
class TribunalModeratorFeeTest : PostgresRepositoryTest() {
    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var cases: TribunalCaseRepository

    @Autowired private lateinit var votes: TribunalVoteRepository

    @Autowired private lateinit var games: GameRepository

    @Autowired private lateinit var balances: UserBalanceRepository

    @Autowired private lateinit var ledger: BalanceTransactionRepository

    @Autowired private lateinit var refunds: FairPlayRefundRepository

    @Autowired private lateinit var userRatings: UserRatingRepository

    @Autowired private lateinit var history: RatingHistoryRepository

    @Autowired private lateinit var reputationEvents: ReputationEventRepository

    @Autowired private lateinit var entityManager: EntityManager

    private lateinit var money: MoneyService
    private lateinit var refundService: FairPlayRefundService
    private lateinit var service: TribunalService
    private lateinit var feeService: ModeratorFeeService
    private lateinit var victim: User
    private lateinit var accused: User

    /** The five seats on the original panel, every one of them a real account. */
    private lateinit var panel: List<User>

    @BeforeEach
    fun setUp() {
        money = MoneyService(balances, ledger, MoneyProperties(enforce = true))
        feeService =
            ModeratorFeeService(
                moneyService = money,
                userRepository = users,
                fairPlayRefundRepository = refunds,
                props = TribunalModeratorProperties(),
            )
        refundService =
            FairPlayRefundService(
                gameRepository = games,
                moneyService = money,
                fairPlayRefundRepository = refunds,
                userRepository = users,
                ratingService = RatingService(userRatings, history, users),
                ratingHistoryRepository = history,
                eventPublisher = ApplicationEventPublisher {},
            )
        service =
            TribunalService(
                tribunalCaseRepository = cases,
                tribunalVoteRepository = votes,
                moderatorService = mock(TribunalModeratorService::class.java),
                userRepository = users,
                gameRepository = games,
                reputationService = ReputationService(users, reputationEvents),
                accountLockService = mock(AccountLockService::class.java),
                chatMuteService = mock(ChatMuteService::class.java),
                chatModerationService = mock(ChatModerationService::class.java),
                eventPublisher = ApplicationEventPublisher {},
                appealPolicy = mock(TribunalAppealPolicy::class.java),
                fairPlayRefundService = refundService,
                roundAnnulmentService = mock(RoundAnnulmentService::class.java),
                props = TribunalProperties(),
                moderatorFeeService = feeService,
            )

        victim = player("vic", deposit = "5.00")
        // Enough to be made to pay both: the victim's refund takes 10.10 of it,
        // and the fine comes out of what is left rather than out of the refund.
        accused = player("acc", deposit = "20.00")
        panel = (1..5).map { player("mod$it", deposit = "0.00") }

        settledRoundTheAccusedWon()
    }

    @Test
    fun `the victim is repaid first and the panel is paid out of what the fine could still take`() {
        val case = convict(dissenters = 0)

        // 10.10 to the victim, then 20% of the 10.00 stake as the fine.
        assertThat(available(victim)).isEqualByComparingTo("15.10")
        assertThat(available(accused)).isEqualByComparingTo("7.90")
        assertThat(refunds.findByCaseId(case)!!.fineCollectedAmount).isEqualByComparingTo("2.00")

        // Five seats, five ways.
        panel.forEach { reviewer ->
            assertThat(available(reviewer)).`as`("%s", reviewer.nickname).isEqualByComparingTo("0.40")
            assertThat(ledgerOf(reviewer, BalanceTxType.MODERATOR_FEE))
                .containsExactly(BigDecimal("0.40") to case.toString())
        }

        assertThat(ledgerOf(accused, BalanceTxType.FAIRPLAY_FINE))
            .containsExactly(BigDecimal("-2.00") to case.toString())
    }

    @Test
    fun `the reviewer who called it the other way is not paid out of the fine`() {
        val case = convict(dissenters = 1)

        // The fine is the same; it is split between the four who agreed with
        // the verdict, and the one who called it the other way earns nothing.
        assertThat(refunds.findByCaseId(case)!!.fineCollectedAmount).isEqualByComparingTo("2.00")

        val dissenter = panel[DISSENTING_SEAT]

        (panel - dissenter).forEach { reviewer ->
            assertThat(available(reviewer)).`as`("%s", reviewer.nickname).isEqualByComparingTo("0.50")
        }

        assertThat(available(dissenter)).isEqualByComparingTo("0.00")
        assertThat(ledgerOf(dissenter, BalanceTxType.MODERATOR_FEE)).isEmpty()
    }

    @Test
    fun `an overturn gives the fine back to the accused and leaves the panel's fees where they are`() {
        val case = convict(dissenters = 0)

        overturn(case)

        // Both movements come back: the clawback (EG-571) and the fine.
        assertThat(available(accused)).isEqualByComparingTo("20.00")
        assertThat(ledgerOf(accused, BalanceTxType.FAIRPLAY_FINE_RETURN))
            .containsExactly(BigDecimal("2.00") to case.toString())

        // The panel read the evidence and voted: the platform carries its own
        // mistake, and nobody's pay is reversed for it.
        panel.forEach { reviewer ->
            assertThat(available(reviewer)).`as`("%s", reviewer.nickname).isEqualByComparingTo("0.40")
        }

        assertThat(available(victim)).isEqualByComparingTo("15.10")
        assertThat(fineReturnedAt(case)).isNotNull()
    }

    @Test
    fun `the fine goes back once, however often the overturn is told to return it`() {
        val case = convict(dissenters = 0)

        overturn(case)

        feeService.returnFine(refunds.findByCaseId(case)!!, Date())

        assertThat(available(accused)).isEqualByComparingTo("20.00")
        assertThat(ledgerOf(accused, BalanceTxType.FAIRPLAY_FINE_RETURN)).hasSize(1)
    }

    /**
     * The original engine case on round 1 of [GAME]: four seats sealed before
     * the fifth vote convicts, [dissenters] of them calling it NOT_GUILTY.
     */
    private fun convict(dissenters: Int): Long {
        val case = cases.save(openCase(appealOf = null))

        panel.dropLast(1).forEachIndexed { index, reviewer ->
            votes.save(
                TribunalVote(
                    caseId = case.id!!,
                    reviewerNickname = reviewer.nickname,
                    vote =
                        if (index >= DISSENTING_SEAT && dissenters > 0) {
                            VoteChoice.NOT_GUILTY
                        } else {
                            VoteChoice.GUILTY
                        },
                    rationale = RATIONALE,
                    sealedAt = Date(),
                ),
            )
        }

        votes.save(TribunalVote(caseId = case.id!!, reviewerNickname = panel.last().nickname))
        entityManager.flush()

        // The fifth seat always calls it guilty: with one dissenter among the
        // four sealed that is 4-of-5, which is what carries the accusation.
        service.castVote(panel.last().nickname, case.id!!, VoteChoice.GUILTY, RATIONALE)

        assertThat(cases.findById(case.id!!).get().verdict).isEqualTo(Verdict.GUILTY)

        // The verdict is committed before anything appeals it, and what the
        // fine recorded is a conditional update the persistence context never
        // saw. Reading it, or overturning it, from this context without
        // clearing would be reading a row the database has moved on from.
        entityManager.flush()
        entityManager.clear()

        return case.id!!
    }

    /** An appeal of [original], four NOT_GUILTY sealed: the fifth vote overturns it. */
    private fun overturn(original: Long) {
        val appeal = cases.save(openCase(appealOf = original))

        (1..4).forEach { n ->
            votes.save(
                TribunalVote(
                    caseId = appeal.id!!,
                    reviewerNickname = "eg667appeal$n",
                    vote = VoteChoice.NOT_GUILTY,
                    rationale = RATIONALE,
                    sealedAt = Date(),
                ),
            )
        }

        votes.save(TribunalVote(caseId = appeal.id!!, reviewerNickname = "eg667appeal5"))
        entityManager.flush()

        service.castVote("eg667appeal5", appeal.id!!, VoteChoice.NOT_GUILTY, RATIONALE)

        assertThat(cases.findById(original).get().overturnedByCaseId).isEqualTo(appeal.id)
    }

    private fun openCase(appealOf: Long?) =
        TribunalCase(
            type = TribunalCaseType.ENGINE_ASSISTANCE,
            gameId = GAME,
            roundNumber = 1,
            accusedNickname = accused.nickname,
            evidence = "eg667",
            status = CaseStatus.OPEN,
            appealOfCaseId = appealOf,
            statement = appealOf?.let { "The preparation file predates the game by a month, and I can show it." },
            openedAt = Date(),
            closesAt = Date.from(Instant.now().plus(Duration.ofHours(1))),
        )

    /** Round 1 of [GAME]: the accused, white, beat the victim for [STAKE], the house taking [RAKE]. */
    private fun settledRoundTheAccusedWon() {
        val lobby =
            LobbyGame(
                id = GAME,
                bet = STAKE,
                timeLimit = GameTimeLimit.LIMITED,
                time = 300_000,
                variant = GameVariant.CLASSIC,
                recordable = false,
                side = GameSideSelection.WHITE,
                whitePlayer = accused,
                blackPlayer = victim,
                creatorNickname = accused.nickname,
                creator = accused,
                type = GameType.PUBLIC,
            ).also { entityManager.persist(it) }

        val game =
            Game(
                id = GAME,
                lobby = lobby,
                allMoves = emptyList(),
                timeLimit = GameTimeLimit.LIMITED,
                status = GameStatus.RESIGN,
                winnerSide = GameSide.WHITE,
                whitePlayerNickname = accused.nickname,
                blackPlayerNickname = victim.nickname,
            )

        entityManager.persist(game)
        entityManager.persist(
            GameRound(game = game, number = 1, status = GameStatus.RESIGN).also {
                it.winnerSide = GameSide.WHITE
                it.whitePlayerId = accused.id
                it.blackPlayerId = victim.id
                it.whitePlayerNickname = accused.nickname
                it.blackPlayerNickname = victim.nickname
                it.stakeAmount = STAKE
                it.rakeAmount = RAKE
                it.settled = true
                it.endedAt = Instant.now()
            },
        )
        entityManager.flush()
    }

    private fun player(
        name: String,
        deposit: String,
    ): User {
        val user =
            users.save(
                User(email = "eg667-$name@example.com", nickname = "eg667$name", roles = listOf(UserRole.USER)),
            )

        if (BigDecimal(deposit) > BigDecimal.ZERO) {
            money.credit(user, BigDecimal(deposit), BalanceTxType.FIAT_DEPOSIT, null, null)
        }

        return user
    }

    private fun available(user: User): BigDecimal = balances.findByUserIdAndCurrency(user.id!!, "USD")?.availableAmount ?: BigDecimal.ZERO

    private fun ledgerOf(
        user: User,
        type: BalanceTxType,
    ): List<Pair<BigDecimal, String?>> =
        ledger
            .findAllByUserIdOrderByCreatedAtDesc(user.id!!)
            .filter { it.type == type && it.referenceType == MoneyService.REF_TRIBUNAL_CASE }
            .map { it.amount.setScale(2) to it.referenceId }

    /** As the database has it: the stamp is a conditional update the persistence context never sees. */
    private fun fineReturnedAt(caseId: Long): Date? {
        entityManager.flush()
        entityManager.clear()

        return refunds.findByCaseId(caseId)!!.fineReturnedAt
    }

    private companion object {
        /** The seat `convict(dissenters = 1)` has call it the other way: the fourth. */
        const val DISSENTING_SEAT = 3
        const val GAME = "eg667-game"
        const val RATIONALE = "The engine lines match move for move across the game."
        val STAKE = BigDecimal("10.00")
        val RAKE = BigDecimal("0.10")
    }
}
