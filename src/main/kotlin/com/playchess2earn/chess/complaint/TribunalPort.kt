package com.playchess2earn.chess.complaint


/**
 * Opens a Tribunal case from a player report. The implementing adapter lives in
 * the `tribunal` module (which depends on `complaint`), so `complaint` stays
 * free of a dependency on `tribunal` — the edge points the right way and no
 * Spring Modulith cycle forms.
 */
interface TribunalPort {
    fun openCaseFromComplaint(
        complaintId: Long,
        gameId: String,
        roundNumber: Int?,
        accusedNickname: String,
        reporterNickname: String,
        reason: String,
    )
}
