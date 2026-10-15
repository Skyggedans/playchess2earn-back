package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.shared.event.KycDecidedEvent
import org.slf4j.LoggerFactory
import org.springframework.modulith.events.ApplicationModuleListener
import org.springframework.stereotype.Component

/**
 * Sends a withdrawal that waited for the identity check on its way the moment
 * the check is approved (EG-587).
 *
 * A thin adapter: the release is [CryptoWithdrawalService.releaseAwaitingKyc],
 * which reads the request again under its row lock, asks the account's
 * standing again rather than trusting the event, and applies create's rules.
 * The hold sweep runs the same release as the backstop for a request filed
 * while the approval was committing, which this listener cannot see yet.
 *
 * A rejection releases nothing. The request keeps waiting with its money
 * reserved, for its owner to retake the check or cancel it.
 *
 * No second `@Transactional`: `@ApplicationModuleListener` already means
 * REQUIRES_NEW, and adding one stops the application from starting. Nor is a
 * failure swallowed: it leaves the publication incomplete, so the release is
 * tried again, and the sweep would find the request in any case.
 */
@Component
class CryptoKycReleaseListener(
    private val cryptoWithdrawalService: CryptoWithdrawalService,
) {
    @ApplicationModuleListener
    fun onKycDecided(event: KycDecidedEvent) {
        if (!event.isApproved) return

        val released = cryptoWithdrawalService.releaseAwaitingKyc(event.userId)

        if (released > 0) log.info("{} withdrawal(s) of user {} released once the identity check was approved", released, event.userId)
    }

    private companion object {
        private val log = LoggerFactory.getLogger(CryptoKycReleaseListener::class.java)
    }
}
