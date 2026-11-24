package com.playchess2earn.chess.kyc

import io.micrometer.core.instrument.Gauge
import io.micrometer.core.instrument.MeterRegistry
import org.springframework.stereotype.Component

/**
 * `pc2e.kyc.duplicates.awaiting.review` — verifications held because their
 * document is the one another account was verified with (EG-844). The alert
 * `KycDuplicateSuspected` fires while any waits, and reaches the monitoring
 * Telegram group through Alertmanager (EG-786). Read from the database on
 * scrape, a count over an indexed column.
 */
@Component
class KycMetrics(
    registry: MeterRegistry,
    kycVerificationRepository: KycVerificationRepository,
) {
    init {
        Gauge
            .builder("pc2e.kyc.duplicates.awaiting.review") {
                kycVerificationRepository.countByStatus(KycVerificationStatus.DUPLICATE_SUSPECTED).toDouble()
            }.description("KYC submissions held as a suspected duplicate of another verified account")
            .strongReference(true)
            .register(registry)
    }
}
