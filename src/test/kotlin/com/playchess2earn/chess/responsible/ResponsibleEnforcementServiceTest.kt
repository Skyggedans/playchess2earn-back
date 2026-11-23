package com.playchess2earn.chess.responsible

import com.playchess2earn.chess.money.BalanceTransactionRepository
import com.playchess2earn.chess.money.BalanceTxType
import com.playchess2earn.chess.shared.exception.ApiErrorCode
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.springframework.context.ApplicationEventPublisher
import java.math.BigDecimal
import java.util.Date

/**
 * The half of the feature that actually refuses things.
 *
 * The ledger is faked but the type sets are real, because WHICH transactions
 * count is the load-bearing decision here: count escrow and the loss limit
 * fires when a player enters a game rather than when they lose one.
 */
class ResponsibleEnforcementServiceTest {
    private class FakeBalanceTransactionRepository :
        BalanceTransactionRepository by mock(BalanceTransactionRepository::class.java) {
        val sums = mutableMapOf<Set<BalanceTxType>, BigDecimal>()
        var counts = 0L
        val typesAsked = mutableListOf<Collection<BalanceTxType>>()

        override fun sumAmountSince(
            userId: Long,
            types: Collection<BalanceTxType>,
            since: Date,
        ): BigDecimal {
            typesAsked += types

            return sums[types.toSet()] ?: BigDecimal.ZERO
        }

        override fun countSince(
            userId: Long,
            types: Collection<BalanceTxType>,
            since: Date,
        ): Long {
            typesAsked += types

            return counts
        }
    }

    private val ledger = FakeBalanceTransactionRepository()
    private val limitsRepository = FakeResponsibleLimitsRepository()
    private val changeRepository = FakeResponsibleLimitChangeRepository()
    private val breakRepository = FakeResponsibleBreakRepository()
    private val properties = ResponsibleProperties()

    private val usageService = ResponsibleUsageService(ledger)
    private val limitsService =
        ResponsibleLimitsService(
            limitsRepository,
            changeRepository,
            properties,
            mock(ApplicationEventPublisher::class.java),
        )
    private val breakService = ResponsibleBreakService(
        breakRepository,
        properties,
        mock(ApplicationEventPublisher::class.java),
    )

    private fun service(properties: ResponsibleProperties = this.properties) =
        ResponsibleEnforcementService(limitsService, breakService, usageService, properties)

    private val userId = 7L

    private fun deposited(amount: String) {
        ledger.sums[ResponsibleUsageService.DEPOSIT_TYPES.toSet()] = BigDecimal(amount)
    }

    private fun settled(amount: String) {
        ledger.sums[ResponsibleUsageService.SETTLEMENT_TYPES.toSet()] = BigDecimal(amount)
    }

    @Test
    fun `with no limits set nothing is refused`() {
        assertThat(service().stakeRefusal(userId, BigDecimal("1000"))).isNull()
        assertThat(service().depositRefusal(userId, BigDecimal("9999"), BigDecimal.ZERO)).isNull()
    }

    @Test
    fun `a stake equal to the per-game cap is allowed`() {
        limitsService.request(userId, ResponsibleLimitField.STAKE_PER_GAME, BigDecimal("25"))

        assertThat(service().stakeRefusal(userId, BigDecimal("25"))).isNull()
    }

    @Test
    fun `a stake over the per-game cap is refused`() {
        limitsService.request(userId, ResponsibleLimitField.STAKE_PER_GAME, BigDecimal("25"))

        assertThat(service().stakeRefusal(userId, BigDecimal("50"))?.code)
            .isEqualTo(ApiErrorCode.RG_STAKE_LIMIT)
    }

    @Test
    fun `a free game is never refused, whatever is set`() {
        limitsService.request(userId, ResponsibleLimitField.STAKE_PER_GAME, BigDecimal("5"))
        breakService.startTimeout(userId, 7)

        assertThat(service().stakeRefusal(userId, BigDecimal.ZERO)).isNull()
    }

    @Test
    fun `reaching the loss limit pauses money games`() {
        limitsService.request(userId, ResponsibleLimitField.LOSS_DAILY, BigDecimal("50"))
        settled("-50")

        assertThat(service().stakeRefusal(userId, BigDecimal("5"))?.code)
            .isEqualTo(ApiErrorCode.RG_LOSS_LIMIT)
    }

    @Test
    fun `being down less than the loss limit still allows a game`() {
        limitsService.request(userId, ResponsibleLimitField.LOSS_DAILY, BigDecimal("50"))
        settled("-49.99")

        assertThat(service().stakeRefusal(userId, BigDecimal("5"))).isNull()
    }

    @Test
    fun `a winning day is zero loss, never a credit against tomorrow`() {
        limitsService.request(userId, ResponsibleLimitField.LOSS_DAILY, BigDecimal("50"))
        settled("120")

        assertThat(usageService.lostSince(userId, Date(0))).isEqualByComparingTo("0")
        assertThat(service().stakeRefusal(userId, BigDecimal("5"))).isNull()
    }

    @Test
    fun `escrow movements are not losses`() {
        limitsService.request(userId, ResponsibleLimitField.LOSS_DAILY, BigDecimal("50"))
        service().stakeRefusal(userId, BigDecimal("5"))

        assertThat(ledger.typesAsked).isNotEmpty
        assertThat(ledger.typesAsked.flatten())
            .doesNotContain(BalanceTxType.GAME_RESERVE, BalanceTxType.GAME_RESERVE_RELEASE)
    }

    @Test
    fun `commission counts against the loss limit but not against the game count`() {
        assertThat(ResponsibleUsageService.SETTLEMENT_TYPES).contains(BalanceTxType.COMMISSION)
        assertThat(ResponsibleUsageService.GAME_COUNT_TYPES).doesNotContain(BalanceTxType.COMMISSION)
    }

    /**
     * The cancel penalty was a COMMISSION row until it got a type of its own
     * (EG-528). The owner's decision: it counts wherever the commission does,
     * so no limit moves -- a loss, and no game.
     */
    @Test
    fun `a cancel penalty counts against the loss limit as it did, and is still no game`() {
        assertThat(ResponsibleUsageService.SETTLEMENT_TYPES.map { it.name }).contains("COMMISSION", "CANCEL_PENALTY")
        assertThat(ResponsibleUsageService.GAME_COUNT_TYPES.map { it.name }).doesNotContain("COMMISSION", "CANCEL_PENALTY")
    }

    @Test
    fun `moving your own money is not a loss`() {
        assertThat(ResponsibleUsageService.SETTLEMENT_TYPES)
            .doesNotContain(
                BalanceTxType.CRYPTO_DEPOSIT,
                BalanceTxType.CRYPTO_WITHDRAWAL,
                BalanceTxType.REFERRAL_BONUS,
                BalanceTxType.ADJUSTMENT,
            )
    }

    @Test
    fun `a deposit that fits under the daily cap is not refused`() {
        limitsService.request(userId, ResponsibleLimitField.DEPOSIT_DAILY, BigDecimal("500"))
        deposited("450")

        assertThat(service().depositRefusal(userId, BigDecimal("50"), BigDecimal.ZERO)).isNull()
    }

    @Test
    fun `a deposit that would pass the daily cap is refused`() {
        limitsService.request(userId, ResponsibleLimitField.DEPOSIT_DAILY, BigDecimal("500"))
        deposited("450")

        assertThat(service().depositRefusal(userId, BigDecimal("60"), BigDecimal.ZERO)?.code)
            .isEqualTo(ApiErrorCode.RG_DEPOSIT_LIMIT)
    }

    @Test
    fun `a deposit already promised counts against the cap`() {
        limitsService.request(userId, ResponsibleLimitField.DEPOSIT_DAILY, BigDecimal("500"))
        deposited("400")

        assertThat(service().depositRefusal(userId, BigDecimal("50"), BigDecimal.ZERO)).isNull()
        assertThat(service().depositRefusal(userId, BigDecimal("50"), BigDecimal("100"))?.code)
            .isEqualTo(ApiErrorCode.RG_DEPOSIT_LIMIT)
    }

    @Test
    fun `the deposit headroom names the room left on every cap that is set`() {
        limitsService.request(userId, ResponsibleLimitField.DEPOSIT_DAILY, BigDecimal("500"))
        limitsService.request(userId, ResponsibleLimitField.DEPOSIT_WEEKLY, BigDecimal("1500"))
        deposited("450")

        val headroom = service().depositHeadroom(userId)

        assertThat(headroom).hasSize(2)
        assertThat(headroom.minByOrNull { it.remainingUsd }!!.field)
            .isEqualTo(ResponsibleLimitField.DEPOSIT_DAILY)
        assertThat(headroom.first { it.field == ResponsibleLimitField.DEPOSIT_DAILY }.remainingUsd)
            .isEqualByComparingTo("50")
        assertThat(headroom.first { it.field == ResponsibleLimitField.DEPOSIT_DAILY }.resetsAt)
            .isAfter(Date())
    }

    @Test
    fun `a cap already used up leaves no room rather than negative room`() {
        limitsService.request(userId, ResponsibleLimitField.DEPOSIT_DAILY, BigDecimal("500"))
        deposited("620")

        assertThat(service().depositHeadroom(userId).first().remainingUsd).isEqualByComparingTo("0")
    }

    @Test
    fun `a timeout refuses both staking and depositing, and says which`() {
        breakService.startTimeout(userId, 7)

        assertThat(service().stakeRefusal(userId, BigDecimal("5"))?.code)
            .isEqualTo(ApiErrorCode.RG_TIMEOUT_ACTIVE)
        assertThat(service().depositRefusal(userId, BigDecimal("5"), BigDecimal.ZERO)?.code)
            .isEqualTo(ApiErrorCode.RG_TIMEOUT_ACTIVE)
    }

    @Test
    fun `a self-exclusion refuses under its own code`() {
        breakService.startSelfExclusion(userId, 6)

        assertThat(service().stakeRefusal(userId, BigDecimal("5"))?.code)
            .isEqualTo(ApiErrorCode.RG_SELF_EXCLUDED)
    }

    @Test
    fun `a break is answered before a limit, because they are different screens`() {
        limitsService.request(userId, ResponsibleLimitField.STAKE_PER_GAME, BigDecimal("5"))
        breakService.startTimeout(userId, 7)

        assertThat(service().stakeRefusal(userId, BigDecimal("500"))?.code)
            .isEqualTo(ApiErrorCode.RG_TIMEOUT_ACTIVE)
    }

    @Test
    fun `with enforcement switched off nothing is refused`() {
        limitsService.request(userId, ResponsibleLimitField.STAKE_PER_GAME, BigDecimal("5"))
        breakService.startSelfExclusion(userId, null)

        val off = service(ResponsibleProperties(enforce = false))

        assertThat(off.stakeRefusal(userId, BigDecimal("500"))).isNull()
        assertThat(off.depositRefusal(userId, BigDecimal("500"), BigDecimal.ZERO)).isNull()
    }

    @Test
    fun `a timeout or a self-exclusion refuses buying AI analysis credits, under the stake's codes`() {
        breakService.startTimeout(userId, 7)

        assertThat(service().purchaseRefusal(userId)?.code).isEqualTo(ApiErrorCode.RG_TIMEOUT_ACTIVE)

        breakService.startSelfExclusion(userId + 1, 6)

        assertThat(service().purchaseRefusal(userId + 1)?.code).isEqualTo(ApiErrorCode.RG_SELF_EXCLUDED)
    }

    @Test
    fun `a purchase is no stake and no loss, so neither the per-game cap nor a reached loss limit refuses it`() {
        limitsService.request(userId, ResponsibleLimitField.STAKE_PER_GAME, BigDecimal("5"))
        limitsService.request(userId, ResponsibleLimitField.LOSS_DAILY, BigDecimal("50"))
        settled("-50")

        assertThat(service().stakeRefusal(userId, BigDecimal("1"))?.code).isEqualTo(ApiErrorCode.RG_LOSS_LIMIT)
        assertThat(service().purchaseRefusal(userId)).isNull()
    }

    @Test
    fun `with enforcement switched off a purchase is not refused during a break either`() {
        breakService.startSelfExclusion(userId, null)

        assertThat(service(ResponsibleProperties(enforce = false)).purchaseRefusal(userId)).isNull()
    }

    @Test
    fun `a raise still inside its 24 hours does not loosen anything yet`() {
        limitsService.request(userId, ResponsibleLimitField.STAKE_PER_GAME, BigDecimal("10"))
        limitsService.request(userId, ResponsibleLimitField.STAKE_PER_GAME, BigDecimal("250"))

        assertThat(service().stakeRefusal(userId, BigDecimal("50"))?.code)
            .isEqualTo(ApiErrorCode.RG_STAKE_LIMIT)
    }
}
