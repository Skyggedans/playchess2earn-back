package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.money.MoneyService
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.time.Instant
import java.util.Date

/**
 * Drives approved withdrawals on-chain: broadcasts APPROVED → PROCESSING, then
 * polls PROCESSING → COMPLETED (settle the ledger) / FAILED (refund the hold).
 * Each withdrawal is advanced in isolation; a send failure leaves it APPROVED to
 * retry, and PENDING poll results are left alone so a still-live tx is never
 * refunded (double-pay guard). Runs single-instance under @SchedulerLock.
 */
@Service
class CryptoWithdrawalProcessor(
    senders: List<CryptoWithdrawalSender>,
    private val cryptoWithdrawalRepository: CryptoWithdrawalRepository,
    private val moneyService: MoneyService,
    private val autoWithdrawalPauseService: AutoWithdrawalPauseService,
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
        cryptoWithdrawalRepository
            .findAllByStatus(CryptoWithdrawalStatus.APPROVED)
            .filter { it.network == network }
            .forEach { withdrawal ->
                try {
                    val txHash = sender.send(withdrawal)
                    cryptoWithdrawalRepository.save(
                        withdrawal.copy(
                            status = CryptoWithdrawalStatus.PROCESSING,
                            txHash = txHash,
                            submittedAt = Date.from(Instant.now()),
                        ),
                    )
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
}
