package com.playchess2earn.chess.collusion

/**
 * Opens a Tribunal case for a reviewed collusion finding.
 *
 * Declared here and implemented in `tribunal` because the edge already runs the
 * other way — the payout hold has `tribunal` reading `collusion` — so a direct
 * call would close a cycle. Same inversion as `complaint/TribunalPort`.
 *
 * The **evidence handed over must be publication-safe**. It reaches
 * `TribunalCase.evidence`, which is rendered verbatim on public endpoints, and
 * the panel that reads it is made of ordinary players. No addresses, no IPs, no
 * rates, no thresholds.
 */
interface CaseOpeningPort {
    /**
     * Returns the new case's id, or null when a case for this account already
     * stands and a second would just split the panel's attention.
     */
    fun openWinTradingCase(
        accusedNickname: String,
        gameId: String?,
        roundNumber: Int?,
        evidence: String,
        findingId: Long?,
    ): Long?
}
