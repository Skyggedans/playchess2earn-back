package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.money.MoneyService
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component

/**
 * Applies what a payout's poll found to the withdrawal and its money.
 *
 * Lands first as the processor's transitions moved over unchanged, so the
 * tests can drive them by id (EG-582): not yet one transaction, not yet under
 * the row's lock, and blind to whether the row still names the transaction
 * the poll looked at. That is the fix.
 */
@Component
class CryptoWithdrawalSettlement(
    private val cryptoWithdrawalRepository: CryptoWithdrawalRepository,
    private val moneyService: MoneyService,
    private val autoWithdrawalPauseService: AutoWithdrawalPauseService,
    private val cryptoProperties: CryptoProperties,
    private val meterRegistry: MeterRegistry,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    fun complete(
        id: Long,
        txHash: String,
    ): Boolean {
        val withdrawal = cryptoWithdrawalRepository.findById(id).orElseThrow()

        moneyService.settleWithdrawal(withdrawal.user, withdrawal.totalChargeUsd, withdrawal.id.toString())
        cryptoWithdrawalRepository.save(withdrawal.copy(status = CryptoWithdrawalStatus.COMPLETED))

        return true
    }

    fun resend(
        id: Long,
        txHash: String,
    ): Boolean {
        val withdrawal = cryptoWithdrawalRepository.findById(id).orElseThrow()
        val cleared = withdrawal.copy(txHash = null, nonce = null, rawTx = null, submittedAt = null)
        val limit = cryptoProperties.withdrawal.maxResends

        if (withdrawal.resendCount < limit) {
            cryptoWithdrawalRepository.save(
                cleared.copy(status = CryptoWithdrawalStatus.APPROVED, resendCount = withdrawal.resendCount + 1),
            )
            log.warn(
                "Withdrawal {}: tx {} at nonce {} can never be mined, another transaction took its nonce. " +
                    "Sending it again on a new one ({} of {})",
                withdrawal.id,
                withdrawal.txHash,
                withdrawal.nonce,
                withdrawal.resendCount + 1,
                limit,
            )
            meterRegistry.counter(CryptoWithdrawalProcessor.DEAD_METRIC, "outcome", "resent").increment()
        } else {
            cryptoWithdrawalRepository.save(
                cleared.copy(
                    status = CryptoWithdrawalStatus.REQUESTED,
                    holdReason =
                        "Its transaction was knocked out by another one on the same nonce ${withdrawal.resendCount + 1} " +
                            "times. Check the hot wallet's transactions before approving it again.",
                    autoApproveAfter = null,
                ),
            )
            log.warn(
                "Withdrawal {}: tx {} at nonce {} can never be mined, another transaction took its nonce. " +
                    "Sent {} times already: back to the admin queue",
                withdrawal.id,
                withdrawal.txHash,
                withdrawal.nonce,
                withdrawal.resendCount + 1,
            )
            meterRegistry.counter(CryptoWithdrawalProcessor.DEAD_METRIC, "outcome", "held").increment()
        }

        return true
    }

    fun fail(
        id: Long,
        txHash: String,
    ): Boolean {
        val withdrawal = cryptoWithdrawalRepository.findById(id).orElseThrow()

        moneyService.releaseWithdrawal(withdrawal.user, withdrawal.totalChargeUsd)

        val failed =
            cryptoWithdrawalRepository.save(
                withdrawal.copy(status = CryptoWithdrawalStatus.FAILED, failureReason = "On-chain transaction reverted"),
            )

        autoWithdrawalPauseService.pauseIfAutoFiled(failed, failed = true)

        return true
    }
}
