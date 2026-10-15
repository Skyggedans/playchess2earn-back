package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.shared.event.AutoWithdrawalPausedEvent
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * Stops a standing auto-withdrawal instruction the moment the withdrawal it
 * filed ends without paying out.
 *
 * A filed withdrawal's reserve (available -> pending) is the whole reason the
 * scheduler never double-files: the next tick reads a lower balance and does
 * nothing. Both terminal non-COMPLETED outcomes — an admin's rejection and
 * the processor's on-chain failure — return that reserve, so without this the
 * next tick computes the identical excess and files the identical request
 * again. Forever, and for a genuine on-chain failure with no human anywhere
 * in the path.
 *
 * Deliberately built on [CryptoAutoWithdrawalRepository] rather than
 * [CryptoAutoWithdrawalService]: that service already depends on
 * [CryptoWithdrawalService], and [CryptoWithdrawalService] is one of this
 * service's two callers (the other is [CryptoWithdrawalSettlement]) — routing
 * through [CryptoAutoWithdrawalService] would close a bean-construction
 * cycle.
 */
@Service
class AutoWithdrawalPauseService(
    private val cryptoAutoWithdrawalRepository: CryptoAutoWithdrawalRepository,
    private val eventPublisher: ApplicationEventPublisher,
) {
    /**
     * No-ops for a manually-submitted withdrawal ([CryptoWithdrawal.filedByAutoWithdrawal]
     * false) — a human already decided to send that one, so its rejection or
     * failure says nothing about whether the standing instruction is safe to
     * keep running.
     */
    @Transactional
    fun pauseIfAutoFiled(
        withdrawal: CryptoWithdrawal,
        failed: Boolean,
    ) {
        if (!withdrawal.filedByAutoWithdrawal) return

        cryptoAutoWithdrawalRepository.disableForUser(withdrawal.user.id!!)

        eventPublisher.publishEvent(
            AutoWithdrawalPausedEvent(userId = withdrawal.user.id!!, failed = failed, withdrawalId = withdrawal.id),
        )
    }
}
