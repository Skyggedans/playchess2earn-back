package com.playchess2earn.chess.kyc

import com.playchess2earn.chess.shared.kyc.KycStanding
import com.playchess2earn.chess.shared.kyc.KycStandingPort
import com.playchess2earn.chess.shared.kyc.KycStatus
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional

/**
 * Answers [KycStandingPort] out of this module's own tables.
 *
 * An approval wins over anything filed after it. That cannot normally happen —
 * an approved account is refused a new submission — but reading the newest row
 * would make "is this account verified" depend on the order two rows were
 * written in, and the withdrawal allowance stops reading an account's history
 * on the strength of that answer. Then the open attempt, then the one begun
 * last ([KycVerificationRepository.findStandingAttempt]).
 */
@Component
class KycStandingAdapter(
    private val kycVerificationRepository: KycVerificationRepository,
) : KycStandingPort {
    @Transactional(readOnly = true)
    override fun standingFor(userId: Long): KycStanding {
        val verification =
            kycVerificationRepository.findStandingAttempt(userId)
                ?: return KycStanding(status = KycStatus.NOT_STARTED)

        return KycStanding(
            status =
                when (verification.status) {
                    KycVerificationStatus.DRAFT -> KycStatus.DRAFT
                    KycVerificationStatus.PENDING -> KycStatus.IN_REVIEW
                    KycVerificationStatus.DUPLICATE_SUSPECTED -> KycStatus.IN_REVIEW
                    KycVerificationStatus.APPROVED -> KycStatus.APPROVED
                    KycVerificationStatus.REJECTED -> KycStatus.REJECTED
                },
            submittedAt = verification.submittedAt,
            decidedAt = verification.decidedAt,
        )
    }
}
