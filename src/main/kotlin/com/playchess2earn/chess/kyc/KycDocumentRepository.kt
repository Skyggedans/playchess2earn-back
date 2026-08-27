package com.playchess2earn.chess.kyc

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.stereotype.Repository

@Repository
interface KycDocumentRepository : JpaRepository<KycDocument, Long> {
    fun findAllByVerificationId(verificationId: Long): List<KycDocument>

    fun findFirstByVerificationIdAndKind(verificationId: Long, kind: KycDocumentKind): KycDocument?
}
