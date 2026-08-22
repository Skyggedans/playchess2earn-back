package com.playchess2earn.chess.tribunal

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import java.util.Date

interface TribunalCaseRepository : JpaRepository<TribunalCase, Long> {
    fun findAllByStatusOrderByClosesAtAsc(status: CaseStatus): List<TribunalCase>

    fun findAllByStatusOrderByResolvedAtDesc(status: CaseStatus): List<TribunalCase>

    fun countByStatus(status: CaseStatus): Long

    /**
     * Does an ordinary (non-appeal) case of [type] stand against [accusedNickname]?
     *
     * `AppealOfCaseIdIsNull` is load-bearing, not decoration. This backs three
     * dedupe checks — new report intake, chat-abuse intake and the payout hold —
     * and without it an OPEN appeal of an old case would block every fresh report
     * against that player and hold their withdrawals, which is the opposite of
     * what appealing is supposed to cost them.
     */
    fun existsByAccusedNicknameAndTypeAndStatusAndAppealOfCaseIdIsNull(
        accusedNickname: String,
        type: TribunalCaseType,
        status: CaseStatus,
    ): Boolean

    /** Whether [caseId] has already been appealed. Backed by `uq_tribunal_cases_appeal_of`. */
    fun existsByAppealOfCaseId(caseId: Long): Boolean

    /** The appeal filed against [caseId], if any. */
    fun findByAppealOfCaseId(caseId: Long): TribunalCase?

    /**
     * The player's most recent appeal, whichever case it was against.
     *
     * Exists because a WON appeal lifts the lock, and the lock is what the client
     * otherwise reads the case id from — so the decision that gave somebody their
     * account back would be unreadable the moment it took effect, which is exactly
     * when the e-mail telling them about it arrives.
     */
    fun findFirstByAccusedNicknameAndAppealOfCaseIdIsNotNullOrderByOpenedAtDesc(
        accusedNickname: String,
    ): TribunalCase?

    /**
     * The player's most recent case of [type] that ended in [verdict].
     *
     * Backs the reopen cooldown: an acquittal has to stand for a while, or the
     * next scan re-accuses on exactly the games the panel just cleared.
     */
    fun findFirstByAccusedNicknameAndTypeAndVerdictAndTimedOutFalseOrderByResolvedAtDesc(
        accusedNickname: String,
        type: TribunalCaseType,
        verdict: Verdict,
    ): TribunalCase?

    /**
     * Ids of cases whose term has run out, oldest first.
     *
     * An id projection, not the rows: this runs on a timer against a table that
     * only grows, and the sweeper loads each case again inside its own
     * transaction anyway.
     */
    @Query("select c.id from TribunalCase c where c.status = :status and c.closesAt < :before order by c.closesAt asc")
    fun findIdsByStatusAndClosesAtBefore(
        status: CaseStatus,
        before: Date,
    ): List<Long>

    /** Ids of cases sent to staff longer than the grace period ago. */
    @Query(
        "select c.id from TribunalCase c where c.status = :status " +
            "and (c.resolvedAt is null or c.resolvedAt < :before) order by c.resolvedAt asc",
    )
    fun findIdsByStatusAndResolvedAtBefore(
        status: CaseStatus,
        before: Date,
    ): List<Long>
}
