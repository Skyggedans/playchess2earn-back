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

    /**
     * The attempt begun last, of any kind: by when it was begun, never by id
     * (EG-513) — each replica hands out ids from a block of its own, so the
     * later attempt can carry the lower one.
     */
    fun findFirstByUserIdOrderByCreatedAtDescIdDesc(userId: Long): KycVerification?

    /**
     * The attempt an account's standing is read from: its approval, else its
     * one open attempt (V105), else the one begun last (EG-513).
     *
     * An approval wins over anything filed after it, and the open attempt
     * over any decided one, whatever their dates say: two replicas' clocks
     * need not agree, and the draft a player is filling in is the one their
     * screen has to show.
     */
    fun findStandingAttempt(userId: Long): KycVerification? =
        findFirstByUserIdAndStatus(userId, KycVerificationStatus.APPROVED)
            ?: findFirstByUserIdAndStatusIn(userId, KycVerificationStatus.OPEN_STATUSES)
            ?: findFirstByUserIdOrderByCreatedAtDescIdDesc(userId)

    /** The approval carrying this document fingerprint, if any account has one (EG-844). */
    fun findApprovedByDocumentFingerprint(fingerprint: String): KycVerification? =
        findFirstByDocumentFingerprintAndStatus(fingerprint, KycVerificationStatus.APPROVED)

    fun findFirstByDocumentFingerprintAndStatus(
        fingerprint: String,
        status: KycVerificationStatus,
    ): KycVerification?

    /** How many suspected duplicates wait for a person, for the alert (EG-844). */
    fun countByStatus(status: KycVerificationStatus): Long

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
