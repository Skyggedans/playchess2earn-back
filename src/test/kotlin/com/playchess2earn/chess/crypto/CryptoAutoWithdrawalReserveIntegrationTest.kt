package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.money.BalanceTransactionRepository
import com.playchess2earn.chess.money.MoneyProperties
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.user.AccountLockProvider
import com.playchess2earn.chess.shared.kyc.KycProperties
import com.playchess2earn.chess.shared.kyc.KycStandingPort
import com.playchess2earn.chess.shared.kyc.KycStanding
import com.playchess2earn.chess.shared.kyc.KycStatus
import com.playchess2earn.chess.money.UserBalance
import com.playchess2earn.chess.money.UserBalanceRepository
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.ApplicationEventPublisher
import java.math.BigDecimal

/**
 * The spec's whole idempotency argument, proven against a real Postgres
 * instead of asserted from a mock.
 *
 * Every other test in this suite stubs [CryptoWithdrawalService], so
 * `create()` — and the reserve inside it that the spec calls "the idempotency
 * key" ("No 'last run at' bookkeeping is needed... create() reserves the
 * funds... The ledger is the idempotency key") — has never actually executed
 * anywhere else in this codebase. This wires the real [MoneyService] and
 * [CryptoWithdrawalService] around [PostgresRepositoryTest]'s real repositories,
 * so the reserve genuinely moves available -> pending and a second tick over
 * the resulting (unchanged) balance genuinely files nothing.
 */
class CryptoAutoWithdrawalReserveIntegrationTest : PostgresRepositoryTest() {
    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var userBalances: UserBalanceRepository

    @Autowired private lateinit var balanceTransactions: BalanceTransactionRepository

    @Autowired private lateinit var withdrawals: CryptoWithdrawalRepository

    @Autowired private lateinit var autoWithdrawals: CryptoAutoWithdrawalRepository

    private lateinit var user: User

    private val cryptoProperties =
        CryptoProperties(
            networks = CryptoProperties.Networks(eth = CryptoProperties.Network(enabled = true)),
            withdrawal = CryptoProperties.Withdrawal(enabled = true, dailyLimitUsd = BigDecimal("1000.00")),
        )

    private fun moneyService() = MoneyService(userBalances, balanceTransactions, MoneyProperties())

    private fun withdrawalService(payoutHoldPort: PayoutHoldPort) =
        CryptoWithdrawalService(
            cryptoProperties,
            withdrawals,
            moneyService(),
            payoutHoldPort,
            AutoWithdrawalPauseService(autoWithdrawals, mock(ApplicationEventPublisher::class.java)),
            verified(),
            KycProperties(),
            mock(CryptoWithdrawalConfirmationService::class.java),
        )

    private fun autoWithdrawalService(payoutHoldPort: PayoutHoldPort) =
        CryptoAutoWithdrawalService(
            cryptoProperties = cryptoProperties,
            cryptoAutoWithdrawalRepository = autoWithdrawals,
            cryptoWithdrawalRepository = withdrawals,
            cryptoWithdrawalService = withdrawalService(payoutHoldPort),
            moneyService = moneyService(),
            eventPublisher = mock(ApplicationEventPublisher::class.java),
            walletLockGuard = CryptoWalletLockGuard(mock(AccountLockProvider::class.java)),
        )

    private val noHold =
        object : PayoutHoldPort {
            override fun hold(userId: Long): PayoutHold? = null
        }

    @BeforeEach
    fun setUp() {
        user = users.save(User(email = "u@example.com", nickname = "u", roles = listOf(UserRole.USER)))
        userBalances.saveAndFlush(UserBalance(user = user, availableAmount = BigDecimal("200.00")))
    }

    private fun instruction() =
        autoWithdrawals.saveAndFlush(
            CryptoAutoWithdrawal(
                user = user,
                enabled = true,
                thresholdUsd = BigDecimal("50.00"),
                network = CryptoNetwork.ETH,
                token = CryptoToken.USDT,
                toAddress = "0xdest",
            ),
        )

    private fun balance() = userBalances.findByUserIdAndCurrency(user.id!!, "USD")!!

    @Test
    fun `create genuinely reserves funds, and the next tick over the same balance files nothing`() {
        val service = autoWithdrawalService(noHold)
        // The same in-memory instruction both ticks: runFor never re-reads the
        // instruction's own row (there is no "last run" state to refresh) —
        // proving that is exactly the point, so the fixture must not either.
        val standingInstruction = instruction()
        val filed = service.runFor(standingInstruction)

        assertThat(filed).isNotNull()

        // The real reserve: available drops by the filed excess (200 - 50 =
        // 150), pending rises by the same amount — not a stub standing in for
        // MoneyService.reserveForWithdrawal.
        assertThat(balance().availableAmount).isEqualByComparingTo("50.00")
        assertThat(balance().pendingAmount).isEqualByComparingTo("150.00")

        val secondTick = service.runFor(standingInstruction)

        // available (50.00) now equals the threshold: excess is zero, so the
        // second tick computes nothing to file. If reserveForWithdrawal were a
        // no-op, available would still read 200.00 here and this tick would
        // file a second, identical withdrawal.
        assertThat(secondTick).isNull()
        assertThat(balance().availableAmount).isEqualByComparingTo("50.00")
        assertThat(balance().pendingAmount).isEqualByComparingTo("150.00")
        assertThat(withdrawals.findAllByUserIdOrderByCreatedAtDesc(user.id!!)).hasSize(1)
    }

    @Test
    fun `a payout hold does not block the scheduler from reserving funds`() {
        // The spec's Testing section originally claimed "a payout hold blocks
        // filing". It does not: payoutHoldPort.hold() only suppresses
        // create()'s auto-approval and stamps holdReason — the reserve above
        // it runs exactly the same either way. An account under fair-play
        // review still has its balance reserved by the scheduler every hour;
        // only a human rejecting the resulting request (which now pauses the
        // instruction — see AutoWithdrawalPauseServiceTest) stops it.
        val held =
            object : PayoutHoldPort {
                override fun hold(userId: Long) = PayoutHold("fair-play review in progress", null)
            }
        val service = autoWithdrawalService(held)

        val filed = service.runFor(instruction())

        assertThat(filed).isNotNull()
        assertThat(filed!!.holdReason).isEqualTo("fair-play review in progress")
        assertThat(filed.status).isEqualTo(CryptoWithdrawalStatus.REQUESTED)

        assertThat(balance().availableAmount).isEqualByComparingTo("50.00")
        assertThat(balance().pendingAmount).isEqualByComparingTo("150.00")
    }

    /** A port that answers, as the real adapter does — never null. */
    private fun verified(): KycStandingPort =
        object : KycStandingPort {
            // Verified: what is under test is the reserve, not the identity
            // check every withdrawal now needs (EG-843).
            override fun standingFor(userId: Long) = KycStanding(KycStatus.APPROVED)
        }

}
