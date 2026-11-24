package com.playchess2earn.chess.analysis

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.game.GameStatus
import com.playchess2earn.chess.money.BalanceTransactionRepository
import com.playchess2earn.chess.money.BalanceTxType
import com.playchess2earn.chess.money.MoneyProperties
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.money.UserBalance
import com.playchess2earn.chess.money.UserBalanceRepository
import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.exception.CodedApiException
import com.playchess2earn.chess.shared.geo.GeoGuard
import com.playchess2earn.chess.shared.responsible.ResponsiblePlayPort
import com.playchess2earn.chess.shared.responsible.ResponsibleRefusal
import com.playchess2earn.chess.user.AccountLockProvider
import com.playchess2earn.chess.user.AccountLockSnapshot
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.BDDMockito.willThrow
import org.mockito.Mockito.mock
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate
import java.math.BigDecimal
import java.util.Date
import java.util.Optional
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.sql.DataSource

/**
 * The paid AI game analysis (EG-807) on Postgres, money included: credits
 * bought from the wallet balance and spent one per round on its recap and ten
 * coach questions.
 *
 * Every call runs in a transaction of its own, as a request does, so what is
 * asserted is what was committed: a purchase that fails half-way must leave
 * neither the money moved nor the credits granted.
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class AnalysisCreditServiceTest : PostgresRepositoryTest() {
    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var balances: UserBalanceRepository

    @Autowired private lateinit var ledger: BalanceTransactionRepository

    @Autowired private lateinit var accounts: AnalysisCreditAccountRepository

    @Autowired private lateinit var entries: AnalysisCreditEntryRepository

    @Autowired private lateinit var unlocks: AnalysisUnlockRepository

    @Autowired private lateinit var transactionManager: PlatformTransactionManager

    @Autowired private lateinit var dataSource: DataSource

    private val locks = mock(AccountLockProvider::class.java)
    private val responsible = mock(ResponsiblePlayPort::class.java)
    private val games = mock(GameRepository::class.java)
    private val analyses = mock(GameAnalysisRepository::class.java)
    private val geo = mock(GeoGuard::class.java)
    private val executor = Executors.newFixedThreadPool(2)

    private lateinit var player: User

    private val jdbc: JdbcTemplate
        get() = JdbcTemplate(dataSource)

    private fun service(
        accountRepository: AnalysisCreditAccountRepository = accounts,
        anthropic: AnthropicProperties = AnthropicProperties(enabled = true, apiKey = "key"),
        moneyEnforced: Boolean = false,
    ) = AnalysisCreditService(
        properties = AnalysisCreditProperties(),
        accountRepository = accountRepository,
        entryRepository = entries,
        unlockRepository = unlocks,
        // Off, as on the stand today: a purchase is the player's own money
        // and is charged whatever the stake switch says.
        moneyService = MoneyService(balances, ledger, MoneyProperties(enforce = moneyEnforced)),
        userRepository = users,
        accountLockProvider = locks,
        responsiblePlayPort = responsible,
        gameRepository = games,
        gameAnalysisRepository = analyses,
        anthropic = anthropic,
        geoGuard = geo,
    )

    @BeforeEach
    fun setUp() {
        player = users.save(User(email = "eg807-player@example.com", nickname = "eg807player", roles = listOf(UserRole.USER)))

        // Built before the stubbing: the fake game is a mock stubbed itself.
        val game = CoachFakes.game()

        given(games.findById("g1")).willReturn(Optional.of(game))
        given(analyses.findById(GameAnalysisId("g1", 1))).willReturn(Optional.of(CoachFakes.analysis()))
    }

    @AfterEach
    fun tearDown() {
        executor.shutdownNow()

        listOf("balance_transactions", "user_balances", "analysis_credit_accounts", "analysis_credit_entries", "analysis_unlocks")
            .forEach { jdbc.update("delete from $it where user_id = ?", player.id) }

        users.delete(player)
    }

    private fun fund(amount: String) {
        balances.save(UserBalance(user = player, availableAmount = BigDecimal(amount)))
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> tx(block: () -> T): T = TransactionTemplate(transactionManager).execute { block() } as T

    private fun refusal(block: () -> Unit): ApiException {
        val thrown = runCatching { tx(block) }.exceptionOrNull()

        assertThat(thrown).isInstanceOf(ApiException::class.java)

        return thrown as ApiException
    }

    private fun available(): BigDecimal =
        jdbc.queryForObject("select available_amount from user_balances where user_id = ?", BigDecimal::class.java, player.id)!!

    private fun credits(): Int = service().credits(player.id!!).balance

    private fun purchases(): List<String> =
        jdbc
            .queryForList(
                "select type, amount, reference_type, reference_id from balance_transactions where user_id = ?",
                player.id,
            ).map { "${it["type"]} ${(it["amount"] as BigDecimal).setScale(2).toPlainString()} ${it["reference_type"]}/${it["reference_id"]}" }

    private fun entryKinds(): List<String> =
        jdbc.queryForList("select kind from analysis_credit_entries where user_id = ? order by id", String::class.java, player.id)

    private fun question(): Int = tx { service().takeQuestion(player.id!!, "g1", 1) }

    @Test
    fun `a new account holds the welcome credit before anything is written for it`() {
        val credits = service().credits(player.id!!)

        assertThat(credits.balance).isEqualTo(1)
        assertThat(credits.questionsPerCredit).isEqualTo(10)
        assertThat(credits.packs.map { "${it.id} ${it.credits} ${it.priceUsd.toPlainString()}" })
            .containsExactly("credits-10 10 1.00", "credits-50 50 4.00", "credits-200 200 12.00")
        assertThat(accounts.balanceOf(player.id!!)).isNull()
    }

    @Test
    fun `the welcome credit is granted once, however many times the account is touched`() {
        fund("10.00")

        tx { service().purchase(player.id!!, "credits-10", "key-welcome-1") }
        tx { service().purchase(player.id!!, "credits-10", "key-welcome-2") }

        assertThat(entryKinds()).containsExactly("WELCOME", "PURCHASE", "PURCHASE")
        assertThat(credits()).isEqualTo(21)
    }

    @Test
    fun `a purchase takes the price off the wallet and grants the pack, both in one go`() {
        fund("5.00")

        val result = tx { service().purchase(player.id!!, "credits-50", "key-buy-50") }

        assertThat(result.balance).isEqualTo(51)
        assertThat(result.credits).isEqualTo(50)
        assertThat(result.priceUsd).isEqualByComparingTo("4.00")
        assertThat(result.availableUsd).isEqualByComparingTo("1.00")
        assertThat(result.replayed).isFalse()
        assertThat(available()).isEqualByComparingTo("1.00")
        assertThat(credits()).isEqualTo(51)
        assertThat(purchases()).containsExactly("AI_ANALYSIS_PURCHASE -4.00 AnalysisCreditPurchase/key-buy-50")
    }

    @Test
    fun `a purchase sent twice under one key is bought once, and the second answer says so`() {
        fund("5.00")

        tx { service().purchase(player.id!!, "credits-10", "key-twice") }
        val again = tx { service().purchase(player.id!!, "credits-10", "key-twice") }

        assertThat(again.replayed).isTrue()
        assertThat(again.balance).isEqualTo(11)
        assertThat(available()).isEqualByComparingTo("4.00")
        assertThat(purchases()).hasSize(1)
        assertThat(entryKinds()).containsExactly("WELCOME", "PURCHASE")
    }

    @Test
    fun `two purchases under one key at the same moment charge once`() {
        fund("5.00")

        val start = CountDownLatch(1)
        val buy =
            Callable {
                start.await()
                runCatching { tx { service().purchase(player.id!!, "credits-10", "key-race") } }
            }
        val first = executor.submit(buy)
        val second = executor.submit(buy)

        start.countDown()

        val outcomes = listOf(first.get(20, TimeUnit.SECONDS), second.get(20, TimeUnit.SECONDS))

        assertThat(outcomes.filter { it.isSuccess }).isNotEmpty()
        assertThat(available()).isEqualByComparingTo("4.00")
        assertThat(credits()).isEqualTo(11)
        assertThat(purchases()).hasSize(1)
    }

    @Test
    fun `a key already used for another pack is refused and moves nothing`() {
        fund("20.00")

        tx { service().purchase(player.id!!, "credits-10", "key-reused") }

        val refusal = refusal { service().purchase(player.id!!, "credits-200", "key-reused") }

        assertThat(refusal.statusCode).isEqualTo(HttpStatus.CONFLICT)
        assertThat((refusal as CodedApiException).code).isEqualTo(ApiErrorCode.ANALYSIS_PURCHASE_KEY_REUSED)
        assertThat(available()).isEqualByComparingTo("19.00")
        assertThat(credits()).isEqualTo(11)
    }

    @Test
    fun `a balance short of the price is refused as insufficient funds, and nothing moves`() {
        fund("3.99")

        val refusal = refusal { service().purchase(player.id!!, "credits-50", "key-short") }

        assertThat(refusal.statusCode).isEqualTo(HttpStatus.PAYMENT_REQUIRED)
        assertThat((refusal as CodedApiException).code).isEqualTo(ApiErrorCode.ANALYSIS_INSUFFICIENT_FUNDS)
        assertThat(available()).isEqualByComparingTo("3.99")
        assertThat(purchases()).isEmpty()
        assertThat(credits()).isEqualTo(1)
        assertThat(entries.findByUserIdAndIdempotencyKey(player.id!!, "key-short")).isNull()
    }

    @Test
    fun `a player who never had a balance is refused as insufficient funds too`() {
        val refusal = refusal { service().purchase(player.id!!, "credits-10", "key-no-row") }

        assertThat((refusal as CodedApiException).code).isEqualTo(ApiErrorCode.ANALYSIS_INSUFFICIENT_FUNDS)
        assertThat(purchases()).isEmpty()
    }

    @Test
    fun `a purchase that fails after the debit leaves neither the money moved nor the credits granted`() {
        fund("5.00")

        val failing =
            object : AnalysisCreditAccountRepository by accounts {
                override fun add(
                    userId: Long,
                    delta: Int,
                ): Int = throw IllegalStateException("the credits could not be written")
            }

        val thrown = runCatching { tx { service(accountRepository = failing).purchase(player.id!!, "credits-10", "key-atomic") } }

        assertThat(thrown.exceptionOrNull()).isInstanceOf(IllegalStateException::class.java)
        assertThat(available()).isEqualByComparingTo("5.00")
        assertThat(purchases()).isEmpty()
        assertThat(entryKinds()).isEmpty()
        assertThat(credits()).isEqualTo(1)
    }

    @Test
    fun `an unknown pack is a 404`() {
        fund("5.00")

        val refusal = refusal { service().purchase(player.id!!, "credits-1000000", "key-unknown") }

        assertThat(refusal.statusCode).isEqualTo(HttpStatus.NOT_FOUND)
        assertThat(available()).isEqualByComparingTo("5.00")
    }

    @Test
    fun `a locked account cannot buy credits`() {
        fund("5.00")
        given(locks.lockFor(player.id!!)).willReturn(AccountLockSnapshot(reason = "case", caseId = 1, lockedAt = Date(), lockedUntil = null))

        val refusal = refusal { service().purchase(player.id!!, "credits-10", "key-locked") }

        assertThat(refusal.statusCode).isEqualTo(HttpStatus.LOCKED)
        assertThat(available()).isEqualByComparingTo("5.00")
        assertThat(entryKinds()).isEmpty()
    }

    @Test
    fun `a timeout or a self-exclusion refuses the purchase under its own code, and nothing moves`() {
        fund("5.00")

        listOf(ApiErrorCode.RG_TIMEOUT_ACTIVE, ApiErrorCode.RG_SELF_EXCLUDED).forEach { code ->
            given(responsible.purchaseRefusal(player.id!!)).willReturn(ResponsibleRefusal(code, "Paused"))

            val refusal = refusal { service().purchase(player.id!!, "credits-10", "key-rg-$code") }

            assertThat(refusal.statusCode).isEqualTo(HttpStatus.LOCKED)
            assertThat((refusal as CodedApiException).code).isEqualTo(code)
        }

        assertThat(available()).isEqualByComparingTo("5.00")
        assertThat(purchases()).isEmpty()
    }

    @Test
    fun `a region where real money is not offered cannot buy credits, as it cannot deposit or stake`() {
        fund("5.00")
        willThrow(CodedApiException(HttpStatus.FORBIDDEN, ApiErrorCode.GEO_FREE_PLAY_ONLY, "Not here"))
            .given(geo)
            .requireRealMoneyAllowed()

        val refusal = refusal { service().purchase(player.id!!, "credits-10", "key-geo") }

        assertThat(refusal.statusCode).isEqualTo(HttpStatus.FORBIDDEN)
        assertThat((refusal as CodedApiException).code).isEqualTo(ApiErrorCode.GEO_FREE_PLAY_ONLY)
        assertThat(available()).isEqualByComparingTo("5.00")
        assertThat(purchases()).isEmpty()
        assertThat(entryKinds()).isEmpty()
    }

    @Test
    fun `spending a credit already held is no money movement, so the region does not stop an unlock`() {
        willThrow(CodedApiException(HttpStatus.FORBIDDEN, ApiErrorCode.GEO_BLOCKED, "Not here"))
            .given(geo)
            .requireRealMoneyAllowed()

        assertThat(tx { service().unlock(player.id!!, "g1", 1) }.unlocked).isTrue()
    }

    @Test
    fun `the welcome credit unlocks a round with ten questions`() {
        val state = tx { service().unlock(player.id!!, "g1", 1) }

        assertThat(state.unlocked).isTrue()
        assertThat(state.questionsLeft).isEqualTo(10)
        assertThat(state.creditBalance).isZero()
        assertThat(entryKinds()).containsExactly("WELCOME", "UNLOCK")
        assertThat(service().isUnlocked(player.id!!, "g1", 1)).isTrue()
        assertThat(service().isUnlocked(player.id!!, "g1", 2)).isFalse()
    }

    @Test
    fun `unlocking a round twice charges once`() {
        fund("1.00")
        tx { service().purchase(player.id!!, "credits-10", "key-unlock-twice") }

        tx { service().unlock(player.id!!, "g1", 1) }
        val again = tx { service().unlock(player.id!!, "g1", 1) }

        assertThat(again.questionsLeft).isEqualTo(10)
        assertThat(again.creditBalance).isEqualTo(10)
        assertThat(entryKinds()).containsExactly("WELCOME", "PURCHASE", "UNLOCK")
    }

    @Test
    fun `two taps on unlock at the same moment spend one credit`() {
        val start = CountDownLatch(1)
        val unlock =
            Callable {
                start.await()
                runCatching { tx { service().unlock(player.id!!, "g1", 1) } }
            }
        val first = executor.submit(unlock)
        val second = executor.submit(unlock)

        start.countDown()

        assertThat(listOf(first.get(20, TimeUnit.SECONDS), second.get(20, TimeUnit.SECONDS))).allSatisfy { assertThat(it.isSuccess).isTrue() }
        assertThat(entryKinds()).containsExactly("WELCOME", "UNLOCK")
        assertThat(service().unlockState(player.id!!, "g1", 1).questionsLeft).isEqualTo(10)
    }

    @Test
    fun `with no credit left an unlock is refused and nothing is unlocked`() {
        tx { service().unlock(player.id!!, "g1", 1) }
        val series = CoachFakes.game(currentRound = 2)

        given(analyses.findById(GameAnalysisId("g1", 2))).willReturn(Optional.of(CoachFakes.analysis()))
        given(games.findById("g1")).willReturn(Optional.of(series))

        val refusal = refusal { service().unlock(player.id!!, "g1", 2) }

        assertThat(refusal.statusCode).isEqualTo(HttpStatus.PAYMENT_REQUIRED)
        assertThat((refusal as CodedApiException).code).isEqualTo(ApiErrorCode.ANALYSIS_NO_CREDITS)
        assertThat(service().isUnlocked(player.id!!, "g1", 2)).isFalse()
    }

    @Test
    fun `ten questions are counted, the eleventh is refused as exhausted, and a credit adds ten more`() {
        fund("1.00")
        tx { service().purchase(player.id!!, "credits-10", "key-topup") }
        tx { service().unlock(player.id!!, "g1", 1) }

        val left = (1..10).map { question() }

        assertThat(left).containsExactly(9, 8, 7, 6, 5, 4, 3, 2, 1, 0)

        val exhausted = refusal { service().takeQuestion(player.id!!, "g1", 1) }

        assertThat((exhausted as CodedApiException).code).isEqualTo(ApiErrorCode.ANALYSIS_QUESTIONS_EXHAUSTED)

        val topped = tx { service().unlock(player.id!!, "g1", 1) }

        assertThat(topped.questionsLeft).isEqualTo(10)
        assertThat(topped.creditBalance).isEqualTo(9)
        assertThat(entryKinds()).containsExactly("WELCOME", "PURCHASE", "UNLOCK", "TOP_UP")
        assertThat(question()).isEqualTo(9)
    }

    @Test
    fun `a question about a round nobody unlocked is refused as locked`() {
        val refusal = refusal { service().takeQuestion(player.id!!, "g1", 1) }

        assertThat(refusal.statusCode).isEqualTo(HttpStatus.PAYMENT_REQUIRED)
        assertThat((refusal as CodedApiException).code).isEqualTo(ApiErrorCode.ANALYSIS_LOCKED)
    }

    @Test
    fun `a question given back is free to ask again, and nothing goes below what was sold`() {
        tx { service().unlock(player.id!!, "g1", 1) }

        assertThat(question()).isEqualTo(9)
        assertThat(service().giveQuestionBack(player.id!!, "g1", 1)).isEqualTo(10)
        assertThat(service().giveQuestionBack(player.id!!, "g1", 1)).isEqualTo(10)
    }

    @Test
    fun `a game still being played, an analysis not ready, or Claude off unlock nothing and spend nothing`() {
        val live = CoachFakes.game(status = GameStatus.PROGRESS)
        val fresh = CoachFakes.game()

        given(games.findById("live")).willReturn(Optional.of(live))
        given(games.findById("fresh")).willReturn(Optional.of(fresh))
        given(analyses.findById(GameAnalysisId("fresh", 1))).willReturn(Optional.of(CoachFakes.analysis(status = GameAnalysisStatus.RUNNING)))

        val playing = refusal { service().unlock(player.id!!, "live", 1) } as CodedApiException
        val running = refusal { service().unlock(player.id!!, "fresh", 1) } as CodedApiException
        val off = refusal { service(anthropic = AnthropicProperties(enabled = false)).unlock(player.id!!, "g1", 1) } as CodedApiException

        assertThat(playing.code).isEqualTo(ApiErrorCode.COACH_GAME_NOT_FINISHED)
        assertThat(running.code).isEqualTo(ApiErrorCode.COACH_ANALYSIS_NOT_READY)
        assertThat(off.code).isEqualTo(ApiErrorCode.COACH_UNAVAILABLE)
        assertThat(entryKinds()).isEmpty()
        assertThat(credits()).isEqualTo(1)
    }

    @Test
    fun `no such game or round is a 404`() {
        given(games.findById("nope")).willReturn(Optional.empty())

        assertThat(refusal { service().unlock(player.id!!, "nope", 1) }.statusCode).isEqualTo(HttpStatus.NOT_FOUND)
        assertThat(refusal { service().unlock(player.id!!, "g1", 2) }.statusCode).isEqualTo(HttpStatus.NOT_FOUND)
    }

    @Test
    fun `the unlock state of a round nobody unlocked reads locked with the credits held`() {
        val state = service().unlockState(player.id!!, "g1", null)

        assertThat(state.unlocked).isFalse()
        assertThat(state.questionsLeft).isZero()
        assertThat(state.creditBalance).isEqualTo(1)
    }

    @Test
    fun `a purchase is charged with the stake switch on as well as off`() {
        fund("1.00")

        tx { service(moneyEnforced = true).purchase(player.id!!, "credits-10", "key-enforced") }

        assertThat(available()).isEqualByComparingTo("0.00")
        assertThat(ledger.findAllByUserIdOrderByCreatedAtDesc(player.id!!).single().type).isEqualTo(BalanceTxType.AI_ANALYSIS_PURCHASE)
    }

    @Test
    fun `a promotion's credits are given once per prize key, on top of the welcome credit`() {
        val first = tx { service().grantPromotional(player.id!!, 20, "PromotionPrize:7") }
        val again = tx { service().grantPromotional(player.id!!, 20, "PromotionPrize:7") }

        assertThat(first).isEqualTo(21)
        assertThat(again).isEqualTo(21)
        assertThat(credits()).isEqualTo(21)
        assertThat(entryKinds()).containsExactly("WELCOME", "PROMO")
    }
}
