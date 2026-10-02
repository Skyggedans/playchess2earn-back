package com.playchess2earn.chess.tribunal

import com.playchess2earn.chess.complaint.TribunalPort
import org.springframework.stereotype.Component


/**
 * Opens Tribunal cases from complaints, implementing the `complaint` module's
 * [TribunalPort] so `complaint` need not depend on `tribunal`.
 */
@Component
class TribunalAdapter(
    private val tribunalService: TribunalService,
) : TribunalPort {
    override fun openCaseFromComplaint(
        complaintId: Long,
        gameId: String,
        roundNumber: Int?,
        accusedNickname: String,
        reporterNickname: String,
        reason: String,
    ) {
        tribunalService.openCaseFromComplaint(complaintId, gameId, roundNumber, accusedNickname, reporterNickname, reason)
    }
}
