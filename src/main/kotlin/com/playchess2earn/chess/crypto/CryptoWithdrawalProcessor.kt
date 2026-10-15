package com.playchess2earn.chess.crypto

import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service

/**
 * Drives approved withdrawals on-chain: broadcasts APPROVED → PROCESSING, then
 * polls PROCESSING → COMPLETED (settle the ledger) / FAILED (refund the hold),
 * or back to APPROVED when its transaction provably can never be mined (DEAD).
 * Each withdrawal is advanced in isolation; a send failure leaves it APPROVED to
 * retry, one rejected since it was listed is skipped, and PENDING poll results
 * are left alone so a still-live tx is never refunded (double-pay guard). What
 * a poll found is applied by [CryptoWithdrawalSettlement], the money and the
 * status in one transaction (EG-582). Runs single-instance under @SchedulerLock.
 */
@Service
class CryptoWithdrawalProcessor(
    senders: List<CryptoWithdrawalSender>,
    private val cryptoWithdrawalRepository: CryptoWithdrawalRepository,
    private val settlement: CryptoWithdrawalSettlement,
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
        // The poll asks the chain out of any transaction: a row lock held
        // across a node's answer would hold up every other decision on it.
        cryptoWithdrawalRepository
            .findAllByStatus(CryptoWithdrawalStatus.PROCESSING)
            .filter { it.network == network }
            .forEach { withdrawal ->
                try {
                    settle(withdrawal, sender.poll(withdrawal))
                } catch (e: Exception) {
                    log.warn("Withdrawal {} poll failed: {}", withdrawal.id, e.message)
                }
            }
    }

    /**
     * Hands [outcome], what the poll of [withdrawal]'s transaction found, to
     * the settlement. The settlement reads the row again under its lock and
     * acts only while it still names that transaction as PROCESSING: the copy
     * this tick listed may be stale by now.
     */
    private fun settle(
        withdrawal: CryptoWithdrawal,
        outcome: WithdrawalSendResult,
    ) {
        // Both senders answer PENDING for a row that names no transaction.
        val txHash = withdrawal.txHash ?: return
        val id = withdrawal.id!!

        val applied =
            when (outcome) {
                WithdrawalSendResult.SUCCESS -> settlement.complete(id, txHash)
                WithdrawalSendResult.FAILED -> settlement.fail(id, txHash)
                WithdrawalSendResult.DEAD -> settlement.resend(id, txHash)
                WithdrawalSendResult.PENDING -> return
            }

        if (!applied) {
            log.info("Withdrawal {} skipped: it no longer names tx {} as PROCESSING, so nothing moved", id, txHash)
        }
    }
}
