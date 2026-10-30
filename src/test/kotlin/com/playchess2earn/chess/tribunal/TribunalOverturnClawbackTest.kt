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
import com.playchess2earn.chess.shared.event.FairPlayVerdictOverturnedEvent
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
 * An engine verdict overturned on appeal gives the accused back what it
 * clawed back, and leaves the victim's refund where it is (EG-571, owner
 * decision 2026-10-14: the platform carries its own mistake, and nobody
 * innocent is debited for it).
 *
 * Against Postgres with money enforced, through the real verdict and the real
 * overturn: the accused beat the victim for [STAKE] with a [RAKE] taken; the
 * panel convicts, which claws back what the accused still had and repays the
 * victim in full; a fresh panel overturns.
 */
class TribunalOverturnClawbackTest : PostgresRepositoryTest() {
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

    private val published = mutableListOf<Any>()

    private lateinit var money: MoneyService
    private lateinit var refundService: FairPlayRefundService
    private lateinit var service: TribunalService
    private lateinit var victim: User
    private lateinit var accused: User

    @BeforeEach
    fun setUp() {
        money = MoneyService(balances, ledger, MoneyProperties(enforce = true))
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
                eventPublisher = ApplicationEventPublisher { published.add(it) },
                appealPolicy = mock(TribunalAppealPolicy::class.java),
                fairPlayRefundService = refundService,
                roundAnnulmentService = mock(RoundAnnulmentService::class.java),
                props = TribunalProperties(),
                // The real fee service: this case's reviewers are names that
                // belong to nobody, so no fine is charged — which is exactly
                // what keeps the clawback arithmetic below untouched (EG-667).
                moderatorFeeService =
                    ModeratorFeeService(
                        moneyService = money,
                        userRepository = users,
                        fairPlayRefundRepository = refunds,
                        props = TribunalModeratorProperties(),
                    ),
            )

        victim = player("vic", deposit = "5.00")
        accused = player("acc", deposit = "7.00")

        settledRoundTheAccusedWon()
    }

    @Test
    fun `an overturn credits the accused exactly what the verdict clawed back, and the victim keeps the refund`() {
        val original = convict()

        // The verdict took all the accused had, 7.00 of the 10.10 owed, and
        // the platform covered the rest: the victim was repaid in full.
        assertThat(available(accused)).isEqualByComparingTo("0.00")
        assertThat(available(victim)).isEqualByComparingTo("15.10")
        assertThat(refunds.findByCaseId(original)!!.clawedBackAmount).isEqualByComparingTo("7.00")

        overturn(original)

        assertThat(available(accused)).isEqualByComparingTo("7.00")
        assertThat(available(victim)).isEqualByComparingTo("15.10")
        assertThat(ledgerOf(accused, BalanceTxType.FAIRPLAY_CLAWBACK_RETURN)).containsExactly(BigDecimal("7.00") to original.toString())
        assertThat(ledgerOf(victim, BalanceTxType.FAIRPLAY_CLAWBACK_RETURN)).isEmpty()
        assertThat(clawbackReturnedAt(original)).isNotNull()
    }

    @Test
    fun `the clawback goes back once, however often the overturn is told to return it`() {
        val original = convict()

        overturn(original)

        refundService.returnClawback(original, Date())

        assertThat(available(accused)).isEqualByComparingTo("7.00")
        assertThat(ledgerOf(accused, BalanceTxType.FAIRPLAY_CLAWBACK_RETURN)).hasSize(1)
    }

    @Test
    fun `the victim is told the verdict was overturned, and of the refund they keep`() {
        val original = convict()

        overturn(original)

        val told = published.filterIsInstance<FairPlayVerdictOverturnedEvent>().single()

        assertThat(told.caseId).isEqualTo(original)
        assertThat(told.opponentUserId).isEqualTo(victim.id)
        assertThat(told.refundUsd).isEqualByComparingTo("10.10")
    }

    /** The original engine case on round 1 of [GAME], four GUILTY sealed: the fifth vote convicts. */
    private fun convict(): Long {
        val case = panel(case(appealOf = null), sealed = VoteChoice.GUILTY, reviewer = "r")

        service.castVote("r5", case, VoteChoice.GUILTY, RATIONALE)

        assertThat(cases.findById(case).get().verdict).isEqualTo(Verdict.GUILTY)

        return case
    }

    /** An appeal of [original], four NOT_GUILTY sealed: the fifth vote overturns it. */
    private fun overturn(original: Long) {
        val appeal = panel(case(appealOf = original), sealed = VoteChoice.NOT_GUILTY, reviewer = "n")

        service.castVote("n5", appeal, VoteChoice.GUILTY, RATIONALE)

        assertThat(cases.findById(original).get().overturnedByCaseId).isEqualTo(appeal)
    }

    private fun case(appealOf: Long?): TribunalCase =
        cases.save(
            TribunalCase(
                type = TribunalCaseType.ENGINE_ASSISTANCE,
                gameId = GAME,
                roundNumber = 1,
                accusedNickname = accused.nickname,
                evidence = "eg571",
                status = CaseStatus.OPEN,
                appealOfCaseId = appealOf,
                statement = appealOf?.let { "The preparation file predates the game by a month, and I can show it." },
                openedAt = Date(),
                closesAt = Date.from(Instant.now().plus(Duration.ofHours(1))),
            ),
        )

    private fun panel(
        case: TribunalCase,
        sealed: VoteChoice,
        reviewer: String,
    ): Long {
        (1..5).forEach { n ->
            val choice = sealed.takeIf { n < 5 }

            votes.save(
                TribunalVote(
                    caseId = case.id!!,
                    reviewerNickname = "$reviewer$n",
                    vote = choice,
                    rationale = choice?.let { RATIONALE },
                    sealedAt = choice?.let { Date() },
                ),
            )
        }

        // On the database, as a vote's row lock reads it back.
        entityManager.flush()

        return case.id!!
    }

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
        val user = users.save(User(email = "eg571-$name@example.com", nickname = "eg571$name", roles = listOf(UserRole.USER)))

        money.credit(user, BigDecimal(deposit), BalanceTxType.FIAT_DEPOSIT, null, null)

        return user
    }

    private fun available(user: User): BigDecimal = balances.findByUserIdAndCurrency(user.id!!, "USD")!!.availableAmount

    private fun ledgerOf(
        user: User,
        type: BalanceTxType,
    ): List<Pair<BigDecimal, String?>> =
        ledger
            .findAllByUserIdOrderByCreatedAtDesc(user.id!!)
            .filter { it.type == type && it.referenceType == MoneyService.REF_TRIBUNAL_CASE }
            .map { it.amount.setScale(2) to it.referenceId }

    /** As the database has it: the stamp is a conditional update, which the persistence context never sees. */
    private fun clawbackReturnedAt(caseId: Long): Date? {
        entityManager.flush()
        entityManager.clear()

        return refunds.findByCaseId(caseId)!!.clawbackReturnedAt
    }

    private companion object {
        const val GAME = "eg571-game"
        const val RATIONALE = "The engine lines match move for move across the game."
        val STAKE = BigDecimal("10.00")
        val RAKE = BigDecimal("0.10")
    }
}
