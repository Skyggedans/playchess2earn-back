package com.playchess2earn.chess.chat

import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

interface ChatReportRepository : JpaRepository<ChatReport, Long> {
    /**
     * Whether this person has already reported this message.
     *
     * One report per person per message: reporting the same line ten times is
     * not ten pieces of evidence, it is one person clicking ten times.
     */
    fun existsByMessageIdAndReporterNickname(
        messageId: UUID,
        reporterNickname: String,
    ): Boolean

    /** Every message reported under one case — what a GUILTY verdict hides. */
    fun findAllByCaseId(caseId: Long): List<ChatReport>
}
