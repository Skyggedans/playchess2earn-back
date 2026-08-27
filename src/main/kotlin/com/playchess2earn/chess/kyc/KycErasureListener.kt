package com.playchess2earn.chess.kyc

import com.playchess2earn.chess.shared.event.AccountClosedEvent
import org.slf4j.LoggerFactory
import org.springframework.modulith.events.ApplicationModuleListener
import org.springframework.stereotype.Component

/**
 * Closing an account destroys the identity documents behind it, immediately.
 *
 * No second `@Transactional`: `@ApplicationModuleListener` already means
 * REQUIRES_NEW, and adding one stops the application from starting.
 *
 * The decision rows survive — see [KycRetentionService]. Only this module's data
 * is dealt with here; everything else holding something on an account listens to
 * the same event for itself, which is why `kyc` has no edge into any of them.
 */
@Component
class KycErasureListener(
    private val kycRetentionService: KycRetentionService,
) {
    @ApplicationModuleListener
    fun onAccountClosed(event: AccountClosedEvent) {
        runCatching { kycRetentionService.eraseFor(event.userId) }
            .onFailure { log.warn("Could not erase identity documents on closure", it) }
    }

    private companion object {
        private val log = LoggerFactory.getLogger(KycErasureListener::class.java)
    }
}
