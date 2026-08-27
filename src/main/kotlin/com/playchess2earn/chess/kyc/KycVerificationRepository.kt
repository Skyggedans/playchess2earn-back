package com.playchess2earn.chess.kyc

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.stereotype.Repository
import java.util.Date

@Repository
interface KycVerificationRepository : JpaRepository<KycVerification, Long> {
    /** The account's open attempt, if it has one. At most one exists (V105). */
    fun findFirstByUserIdAndStatusIn(
        userId: Long,
        statuses: Collection<KycVerificationStatus>,
    ): KycVerification?

    /** The account's approval, if it has one. At most one exists, ever (V105). */
    fun findFirstByUserIdAndStatus(userId: Long, status: KycVerificationStatus): KycVerification?

    /** The most recent attempt of any kind — what an account's standing is read from. */
    fun findFirstByUserIdOrderByIdDesc(userId: Long): KycVerification?

    /** The review queue, oldest submission first. */
    fun findAllByStatusOrderBySubmittedAtAsc(status: KycVerificationStatus): List<KycVerification>

    /** Everything the account has ever submitted — what an erasure has to reach. */
    fun findAllByUserId(userId: Long): List<KycVerification>

    /** Decided long enough ago to purge, and not purged yet. */
    fun findAllByStatusAndDecidedAtBeforeAndPurgedAtIsNull(
        status: KycVerificationStatus,
        decidedAt: Date,
    ): List<KycVerification>
}
