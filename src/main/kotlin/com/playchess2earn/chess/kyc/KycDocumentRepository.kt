package com.playchess2earn.chess.kyc

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.stereotype.Repository

@Repository
interface KycDocumentRepository : JpaRepository<KycDocument, Long> {
    fun findAllByVerificationId(verificationId: Long): List<KycDocument>

    fun findFirstByVerificationIdAndKind(verificationId: Long, kind: KycDocumentKind): KycDocument?

    /**
     * Moves the photographs a reviewer accepted, and that are still held, from
     * one attempt onto another; the rows affected.
     *
     * A retake after a rejection opens a fresh draft, and the rejection screen
     * promises that only the document named below needs another photo. So the
     * accepted ones travel to the draft instead of being shot again. A purged
     * row has no file to carry and a rejected one is the attempt's record, so
     * neither moves. Clears the persistence context: read what you need first.
     */
    @IgnorableReturnValue
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(
        """
        update KycDocument d set d.verification.id = :toVerificationId
        where d.verification.id = :fromVerificationId
          and d.status = com.playchess2earn.chess.kyc.KycDocumentStatus.ACCEPTED
          and d.objectKey is not null
          and d.purgedAt is null
        """,
    )
    fun moveAccepted(
        @Param("fromVerificationId") fromVerificationId: Long,
        @Param("toVerificationId") toVerificationId: Long,
    ): Int
}
