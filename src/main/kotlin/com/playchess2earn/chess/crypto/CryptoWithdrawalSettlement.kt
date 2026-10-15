package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.money.MoneyService
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import java.util.Date

/**
 * Applies what a payout's poll found to the withdrawal and its money: a
 * completion, an on-chain failure, or a transaction that can never be mined.
 *
 * The processor polls out of any transaction, since a node's answer can take
 * seconds, and hands each outcome here with the transaction it looked at. It
 * used to apply them itself, in steps on the copy its tick had listed, each
 * step its own transaction: the money moved, then the status was saved. A
 * save that failed after the money had moved (a database hiccup, a restart in
 * between) left the row PROCESSING, and the next poll moved the money again: a
 * second settle of the held money, or a second release that made available
 * money out of nothing (EG-582).
 *
 * Each outcome is now one transaction. It reads the withdrawal under its row
 * lock and acts only while the row is still PROCESSING on the transaction the
 * poll looked at; the money and the status then commit together or not at
 * all. A row that has moved on was handled already, and nothing happens.
 *
 * The withdrawal's row is locked before the balance's is touched, as approve,
 * reject and the clock's release lock them (EG-581). The other way round, two
 * transitions of one user could each hold the row the other waits for.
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

    /**
     * [txHash] was mined: the held money leaves the platform and the
     * withdrawal is COMPLETED. False when the row no longer names it as
     * PROCESSING, and then nothing moved.
     */
    @Transactional
    fun complete(
        id: Long,
        txHash: String,
    ): Boolean {
        val withdrawal = processing(id, txHash) ?: return false

        moneyService.settleWithdrawal(withdrawal.user, withdrawal.totalChargeUsd, withdrawal.id.toString())
        cryptoWithdrawalRepository.save(withdrawal.copy(status = CryptoWithdrawalStatus.COMPLETED, completedAt = Date()))

        return true
    }

    /**
     * [txHash] can never be mined: another transaction took its nonce
     * (EG-514). Nothing left the hot wallet for it, so the hold stays as it is
     * and the row goes back for a new nonce. After
     * [CryptoProperties.Withdrawal.maxResends] it goes back to an admin
     * instead: REQUESTED with a hold reason and no clock, so only a human
     * approves it again. Each later death after that approval goes straight
     * back to the admin. False when the row no longer names [txHash] as
     * PROCESSING, and then nothing changed.
     */
    @Transactional
    fun resend(
        id: Long,
        txHash: String,
    ): Boolean {
        val withdrawal = processing(id, txHash) ?: return false
        val cleared = withdrawal.copy(txHash = null, nonce = null, rawTx = null, submittedAt = null)
        val limit = cryptoProperties.withdrawal.maxResends
        val now = Date()

        // Read before the save: it merges onto this very instance, and the
        // lines below run after the commit, by when it has lost its transaction
        // and counted this death.
        val id = withdrawal.id
        val deadTx = withdrawal.txHash
        val deadNonce = withdrawal.nonce
        val attempt = withdrawal.resendCount + 1

        if (withdrawal.resendCount < limit) {
            cryptoWithdrawalRepository.save(
                cleared.copy(status = CryptoWithdrawalStatus.APPROVED, resendCount = attempt),
            )
            // After the commit: a count or a line taken before it describes
            // something that may never have happened, and the next poll
            // would describe it again.
            afterCommit {
                log.warn(
                    "Withdrawal {}: tx {} at nonce {} can never be mined, another transaction took its nonce. " +
                        "Sending it again on a new one ({} of {})",
                    id,
                    deadTx,
                    deadNonce,
                    attempt,
                    limit,
                )
                meterRegistry.counter(DEAD_METRIC, "outcome", "resent").increment()
            }
        } else {
            cryptoWithdrawalRepository.save(
                cleared.copy(
                    status = CryptoWithdrawalStatus.REQUESTED,
                    holdReason =
                        "Its transaction was knocked out by another one on the same nonce $attempt " +
                            "times. Check the hot wallet's transactions before approving it again.",
                    autoApproveAfter = null,
                    // Back in the queue as of now, under a review that has no
                    // term; the death counts, or the cancel rule that reads
                    // the count would never see it with max-resends 0.
                    resendCount = attempt,
                    queuedAt = now,
                    // A PROCESSING row has no hold in force: any earlier stamp
                    // belongs to a review its approval ended.
                    reviewStartedAt = now,
                ),
            )
            afterCommit {
                log.warn(
                    "Withdrawal {}: tx {} at nonce {} can never be mined, another transaction took its nonce. " +
                        "Sent {} times already: back to the admin queue",
                    id,
                    deadTx,
                    deadNonce,
                    attempt,
                )
                meterRegistry.counter(DEAD_METRIC, "outcome", "held").increment()
            }
        }

        return true
    }

    /**
     * [txHash] was mined and reverted: the held money goes back to available
     * and the withdrawal is FAILED. False when the row no longer names it as
     * PROCESSING, and then nothing moved.
     */
    @Transactional
    fun fail(
        id: Long,
        txHash: String,
    ): Boolean {
        val withdrawal = processing(id, txHash) ?: return false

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

        return true
    }

    /** Runs [action] once the surrounding transaction has committed, or at once when there is none. */
    private fun afterCommit(action: () -> Unit) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            action()

            return
        }

        TransactionSynchronizationManager.registerSynchronization(
            object : TransactionSynchronization {
                override fun afterCommit() = action()
            },
        )
    }

    /**
     * The withdrawal under its row lock until the transaction ends, while it
     * is still PROCESSING on [txHash]; null once it has moved on. Of two
     * outcomes for one withdrawal at once, the second waits here for the
     * first to commit, then finds the row moved on.
     */
    private fun processing(
        id: Long,
        txHash: String,
    ): CryptoWithdrawal? =
        cryptoWithdrawalRepository
            .findByIdForUpdate(id)
            ?.takeIf { it.status == CryptoWithdrawalStatus.PROCESSING && it.txHash == txHash }

    companion object {
        /** Withdrawals whose transaction could never be mined, by what became of them. */
        const val DEAD_METRIC = "pc2e.crypto.withdrawals.dead"
    }
}
