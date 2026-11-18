package com.playchess2earn.chess.tribunal

import org.springframework.data.jpa.repository.JpaRepository

interface AppealAttachmentRepository : JpaRepository<AppealAttachment, Long> {
    fun findAllByAppealCaseIdOrderByIdAsc(appealCaseId: Long): List<AppealAttachment>

    fun countByAppealCaseId(appealCaseId: Long): Long

    fun findByIdAndAppealCaseId(
        id: Long,
        appealCaseId: Long,
    ): AppealAttachment?
}
