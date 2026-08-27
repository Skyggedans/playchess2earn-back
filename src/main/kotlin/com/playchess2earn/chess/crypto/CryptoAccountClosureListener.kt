package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.shared.event.AccountClosedEvent
import org.slf4j.LoggerFactory
import org.springframework.modulith.events.ApplicationModuleListener
import org.springframework.stereotype.Component

/**
 * Drops the withdrawal confirmation codes of a closed account.
 *
 * They authorise nothing once the account is gone, and each carries a digest
 * bound to a payout destination. The withdrawals themselves stay: they are the
 * ledger, and a closed account does not unmake the money that moved.
 *
 * In `crypto` rather than wherever else listens to this event, so no module
 * reaches into another to tidy up after it.
 *
 * No second `@Transactional`: `@ApplicationModuleListener` already means
 * REQUIRES_NEW, and adding one stops the application from starting.
 */
@Component
class CryptoAccountClosureListener(
    private val cryptoWithdrawalConfirmationService: CryptoWithdrawalConfirmationService,
) {
    @ApplicationModuleListener
    fun onAccountClosed(event: AccountClosedEvent) {
        runCatching { cryptoWithdrawalConfirmationService.forget(event.userId) }
            .onFailure { log.warn("Could not drop withdrawal confirmations on closure", it) }
    }

    private companion object {
        private val log = LoggerFactory.getLogger(CryptoAccountClosureListener::class.java)
    }
}
