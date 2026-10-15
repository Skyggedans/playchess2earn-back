package com.playchess2earn.chess.kyc

import com.playchess2earn.chess.file.PrivateFileService
import com.playchess2earn.chess.shared.kyc.KycProperties
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.Date

/**
 * Letting go of the photographs while keeping the decision.
 *
 * The two are different in kind. "A person verified this account on this date"
 * is the record that justified collecting anything, and a regulator asking about
 * it is the whole reason it exists — the same argument `SponsorConsent` makes
 * about deleting a consent record. The passport photograph justified nothing
 * once it had been read.
 *
 * So a purge clears the object, nulls the key and stamps the row. Nothing is
 * deleted from either table.
 */
@Service
class KycRetentionService(
    private val kycVerificationRepository: KycVerificationRepository,
    private val kycDocumentRepository: KycDocumentRepository,
    private val privateFileService: PrivateFileService,
    private val properties: KycProperties,
) {
    /** Purges every decided submission past its window. Safe to run twice. */
    @Transactional
    fun purgeExpired(now: Date = Date()): Int {
        val approvedBefore = Date(now.time - properties.approvedDocumentRetention.toMillis())
        val rejectedBefore = Date(now.time - properties.rejectedDocumentRetention.toMillis())

        val due =
            kycVerificationRepository.findAllByStatusAndDecidedAtBeforeAndPurgedAtIsNull(
                KycVerificationStatus.APPROVED,
                approvedBefore,
            ) +
                kycVerificationRepository.findAllByStatusAndDecidedAtBeforeAndPurgedAtIsNull(
                    KycVerificationStatus.REJECTED,
                    rejectedBefore,
                )

        due.forEach { purge(it, now) }

        return due.size
    }

    /**
     * Destroys everything this account ever uploaded, now.
     *
     * What an erasure request has to reach, and what closing an account
     * triggers. An undecided submission goes too — there is nobody left to
     * decide it.
     */
    @Transactional
    fun eraseFor(userId: Long): Int {
        val verifications = kycVerificationRepository.findAllByUserId(userId)

        verifications.forEach { purge(it, Date()) }

        return verifications.size
    }

    private fun purge(verification: KycVerification, now: Date) {
        kycDocumentRepository.findAllByVerificationId(verification.id!!).forEach { document ->
            document.objectKey?.let { key ->
                runCatching { privateFileService.delete(key) }
                    .onFailure { log.warn("Could not remove a KYC document blob", it) }
            }

            kycDocumentRepository.save(document.copy(objectKey = null, fileName = null, purgedAt = document.purgedAt ?: now))
        }

        kycVerificationRepository.save(verification.copy(purgedAt = verification.purgedAt ?: now))
    }

    private companion object {
        private val log = LoggerFactory.getLogger(KycRetentionService::class.java)
    }
}
