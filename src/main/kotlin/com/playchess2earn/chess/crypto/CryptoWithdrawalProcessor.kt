package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.money.MoneyService
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service

/**
 * Drives approved withdrawals on-chain: broadcasts APPROVED → PROCESSING, then
 * polls PROCESSING → COMPLETED (settle the ledger) / FAILED (refund the hold),
 * or back to APPROVED when its transaction provably can never be mined (DEAD).
 * Each withdrawal is advanced in isolation; a send failure leaves it APPROVED to
 * retry, one rejected since it was listed is skipped, and PENDING poll results
 * are left alone so a still-live tx is never refunded (double-pay guard). Runs
 * single-instance under @SchedulerLock.
 */
@Service
class CryptoWithdrawalProcessor(
    senders: List<CryptoWithdrawalSender>,
    private val cryptoWithdrawalRepository: CryptoWithdrawalRepository,
    private val settlement: CryptoWithdrawalSettlement,
    private val moneyService: MoneyService,
    private val autoWithdrawalPauseService: AutoWithdrawalPauseService,
    private val cryptoProperties: CryptoProperties,
    private val meterRegistry: MeterRegistry,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    private val sendersByNetwork = senders.associateBy { it.network }

    fun process(network: CryptoNetwork) {
        val sender = sendersByNetwork[network] ?: return

        broadcastApproved(network, sender)
        pollProcessing(network, sender)
    }

    private fun broadcastApproved(
        network: CryptoNetwork,
        sender: CryptoWithdrawalSender,
    ) {
        // Within a tick, the requests filed first are sent first (ties by id).
        // Each copy is as the row was at this read; the sender claims the row
        // before it sends, so one rejected in the meantime is skipped (EG-581).
        cryptoWithdrawalRepository
            .findAllByStatusOrderByCreatedAtAscIdAsc(CryptoWithdrawalStatus.APPROVED)
            .filter { it.network == network }
            .forEach { withdrawal ->
                try {
                    val _ = sender.send(withdrawal)
                } catch (e: WithdrawalNoLongerApprovedException) {
                    log.info("Withdrawal {} skipped: no longer approved when its turn came, so nothing was sent", withdrawal.id)
                } catch (e: Exception) {
                    log.warn("Withdrawal {} send failed, will retry: {}", withdrawal.id, e.message)
                }
            }
    }

    private fun pollProcessing(
        network: CryptoNetwork,
        sender: CryptoWithdrawalSender,
    ) {
        cryptoWithdrawalRepository
            .findAllByStatus(CryptoWithdrawalStatus.PROCESSING)
            .filter { it.network == network }
            .forEach { withdrawal ->
                try {
                    when (sender.poll(withdrawal)) {
                        WithdrawalSendResult.SUCCESS -> complete(withdrawal)
                        WithdrawalSendResult.FAILED -> fail(withdrawal)
                        WithdrawalSendResult.PENDING -> Unit
                        WithdrawalSendResult.DEAD -> resend(withdrawal)
                    }
                } catch (e: Exception) {
                    log.warn("Withdrawal {} poll failed: {}", withdrawal.id, e.message)
                }
            }
    }

    private fun complete(withdrawal: CryptoWithdrawal) {
        moneyService.settleWithdrawal(withdrawal.user, withdrawal.totalChargeUsd, withdrawal.id.toString())
        cryptoWithdrawalRepository.save(withdrawal.copy(status = CryptoWithdrawalStatus.COMPLETED))
    }

    /**
     * Its transaction can never be mined: another took its nonce (EG-514).
     * Nothing left the hot wallet for it, so the hold stays as it is and the
     * row goes back for a new nonce. After [CryptoProperties.Withdrawal.maxResends]
     * it goes back to an admin instead: REQUESTED with a hold reason and no
     * clock, so only a human approves it again. Each later death after that
     * approval goes straight back to the admin.
     */
    private fun resend(withdrawal: CryptoWithdrawal) {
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
            meterRegistry.counter(DEAD_METRIC, "outcome", "resent").increment()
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
            meterRegistry.counter(DEAD_METRIC, "outcome", "held").increment()
        }
    }

    private fun fail(withdrawal: CryptoWithdrawal) {
        moneyService.releaseWithdrawal(withdrawal.user, withdrawal.totalChargeUsd)

        val failed =
            cryptoWithdrawalRepository.save(
                withdrawal.copy(status = CryptoWithdrawalStatus.FAILED, failureReason = "On-chain transaction reverted"),
            )

        // Unlike a rejection, nothing human stands in this path: left running,
        // the same standing instruction would broadcast the identical request
        // to the identical failing address every following tick, burning gas
        // on each revert.
        autoWithdrawalPauseService.pauseIfAutoFiled(failed, failed = true)
    }

    companion object {
        /** Withdrawals whose transaction could never be mined, by what became of them. */
        const val DEAD_METRIC = "pc2e.crypto.withdrawals.dead"
    }
}
