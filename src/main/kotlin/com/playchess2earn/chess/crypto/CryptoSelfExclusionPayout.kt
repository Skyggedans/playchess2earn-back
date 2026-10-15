package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.crypto.dto.CryptoWithdrawalRequestDto
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.event.SelfExclusionPayoutSettledEvent
import com.playchess2earn.chess.shared.event.SelfExclusionStartedEvent
import com.playchess2earn.chess.user.UserRepository
import org.slf4j.LoggerFactory
import org.springframework.context.ApplicationEventPublisher
import org.springframework.modulith.events.ApplicationModuleListener
import org.springframework.stereotype.Component
import java.math.BigDecimal

/**
 * Sends a self-excluded player their balance back.
 *
 * The exclusion dialog promises the money is "returned, not trapped", and that
 * promise has to be kept by the module that owns payouts. It arrives as an
 * event rather than a call so `responsible` never imports a network or a token
 * and `crypto` never learns what a limit is.
 *
 * **No new money path.** The withdrawal goes through
 * [CryptoWithdrawalService.create] exactly as an auto-withdrawal does, so the
 * minimum, the fee, the daily cap, the fund reservation and the fair-play
 * payout hold all apply for free and the two can never drift apart.
 *
 * A standing auto-withdrawal instruction is left behind on purpose. The daily
 * cap means one filing rarely clears the whole balance, and a stake frozen in
 * an open Tribunal case is not available at all yet — the existing scheduler
 * drains the rest day by day and picks the stake up the moment it is released.
 * That is why the deposit address stays open through an exclusion too: money
 * that lands anyway is swept straight back out.
 */
@Component
class CryptoSelfExclusionPayout(
    private val cryptoProperties: CryptoProperties,
    private val cryptoAutoWithdrawalService: CryptoAutoWithdrawalService,
    private val cryptoWithdrawalService: CryptoWithdrawalService,
    private val moneyService: MoneyService,
    private val userRepository: UserRepository,
    private val eventPublisher: ApplicationEventPublisher,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @ApplicationModuleListener
    fun onSelfExclusionStarted(event: SelfExclusionStartedEvent) {
        val user = userRepository.findById(event.userId).orElse(null) ?: return

        val destination = destinationFor(user)

        if (destination == null) {
            settle(event, PayoutState.NO_DESTINATION, withdrawalId = null, amountUsd = null)

            return
        }

        val available = moneyService.findBalance(user)?.availableAmount ?: BigDecimal.ZERO

        if (available <= BigDecimal.ZERO) {
            settle(event, PayoutState.NOTHING_TO_PAY, withdrawalId = null, amountUsd = null)

            return
        }

        // Clamped to today's allowance exactly as `runFor` does: filing the whole
        // balance when it exceeds the daily cap is refused every time, so it
        // would silently never pay out at all.
        val allowance = cryptoWithdrawalService.quote(user, destination.network, null).dailyRemainingUsd
        val amount = available.min(allowance)

        if (amount < cryptoWithdrawalService.minAmountUsd(cryptoProperties.withdrawal)) {
            settle(event, PayoutState.BELOW_MINIMUM, withdrawalId = null, amountUsd = available)

            return
        }

        val withdrawal = runCatching {
            cryptoWithdrawalService.create(
                user,
                CryptoWithdrawalRequestDto(
                    network = destination.network,
                    token = destination.token,
                    toAddress = destination.address,
                    amount = amount,
                ),
                CryptoWithdrawalOrigin.SELF_EXCLUSION,
            )
        }.onFailure {
            // A refusal here is a fair-play hold or a disabled network, not a
            // reason to lose the exclusion. The standing instruction below still
            // gets written, so the balance leaves as soon as the way is clear.
            log.warn("Self-exclusion payout for {} could not be filed: {}", event.userId, it.message)
        }.getOrNull()

        leaveStandingInstruction(user, destination)

        if (withdrawal == null) {
            settle(event, PayoutState.NOTHING_TO_PAY, withdrawalId = null, amountUsd = available)

            return
        }

        settle(event, PayoutState.FILED, withdrawal.id, amount)
    }

    /**
     * Where the money goes: the standing instruction's destination if there is
     * one, otherwise an address this player has already been paid out to.
     *
     * Never a free-form address. The identity check is a person reading photos
     * and the withdrawal confirmation is an e-mailed code that is off by
     * default; neither is a safeguard this path can lean on, so a
     * destination the player has not already proven would let it drain itself — the rule `CryptoAutoWithdrawalService.save`
     * already enforces, restated because this path does not go through it.
     */
    private fun destinationFor(user: com.playchess2earn.chess.user.User): CryptoPayoutAddress? =
        cryptoAutoWithdrawalService
            .find(user)
            ?.let { CryptoPayoutAddress(it.network, it.token, it.toAddress) }
            ?: cryptoAutoWithdrawalService.payoutAddresses(user).firstOrNull()

    private fun leaveStandingInstruction(
        user: com.playchess2earn.chess.user.User,
        destination: CryptoPayoutAddress,
    ) {
        runCatching {
            cryptoAutoWithdrawalService.save(
                user = user,
                enabled = true,
                thresholdUsd = cryptoAutoWithdrawalService.minThresholdUsd(),
                network = destination.network,
                token = destination.token,
                toAddress = destination.address,
            )
        }.onFailure {
            log.warn("Standing payout instruction for {} could not be stored: {}", user.id, it.message)
        }
    }

    private fun settle(
        event: SelfExclusionStartedEvent,
        state: PayoutState,
        withdrawalId: Long?,
        amountUsd: BigDecimal?,
    ) {
        eventPublisher.publishEvent(
            SelfExclusionPayoutSettledEvent(
                userId = event.userId,
                breakId = event.breakId,
                state = state.name,
                withdrawalId = withdrawalId,
                amountUsd = amountUsd,
            ),
        )
    }

    /**
     * Mirrors `responsible`'s own outcome enum by name only — the two modules
     * agree on a String, which is what keeps them from importing each other.
     */
    private enum class PayoutState {
        FILED,
        NO_DESTINATION,
        BELOW_MINIMUM,
        NOTHING_TO_PAY,
    }
}
