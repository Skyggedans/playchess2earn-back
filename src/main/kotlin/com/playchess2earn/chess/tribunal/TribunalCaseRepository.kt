package com.playchess2earn.chess.tribunal

import org.springframework.data.jpa.repository.JpaRepository

interface TribunalCaseRepository : JpaRepository<TribunalCase, Long> {
    fun findAllByStatusOrderByClosesAtAsc(status: CaseStatus): List<TribunalCase>

    fun findAllByStatusOrderByResolvedAtDesc(status: CaseStatus): List<TribunalCase>

    fun countByStatus(status: CaseStatus): Long

    fun existsByAccusedNicknameAndTypeAndStatus(
        accusedNickname: String,
        type: TribunalCaseType,
        status: CaseStatus,
    ): Boolean

    /**
     * The player's most recent case of [type] that ended in [verdict].
     *
     * Backs the reopen cooldown: an acquittal has to stand for a while, or the
     * next scan re-accuses on exactly the games the panel just cleared.
     */
    fun findFirstByAccusedNicknameAndTypeAndVerdictOrderByResolvedAtDesc(
        accusedNickname: String,
        type: TribunalCaseType,
        verdict: Verdict,
    ): TribunalCase?
}
