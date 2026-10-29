package com.playchess2earn.chess.tribunal

import java.sql.Timestamp
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.util.Date

interface TribunalCaseRepository :
    JpaRepository<TribunalCase, Long>,
    TribunalCaseRowLock {
    /**
     * Resolved cases fit to be asked about in a calibration test.
     *
     * Timed-out cases are out for the same reason accuracy scoring excludes
     * them ([TribunalModeratorService.resolvedVerdicts]): a verdict the clock
     * reached is not one a panel reached. Overturned cases are out because the
     * recorded verdict is now the WRONG answer. Appeal rows are out because
     * they ask a different question. The candidate's own cases are out for the
     * obvious reason.
     *
     * Unanimity is checked in the service, where the votes are: a 4-of-5 case
     * is one reasonable people disagreed about, and marking a candidate wrong
     * on it would be the same error the accuracy scoring already refuses.
     */
    @Query(
        """
        select c from TribunalCase c
        where c.status = com.playchess2earn.chess.tribunal.CaseStatus.RESOLVED
          and c.verdict is not null
          and c.timedOut = false
          and c.overturnedAt is null
          and c.appealOfCaseId is null
          and c.accusedNickname is not null
          and c.accusedNickname <> :nickname
          and (c.reporterNickname is null or c.reporterNickname <> :nickname)
        """,
    )
    fun findCalibrationCandidates(@Param("nickname") nickname: String): List<TribunalCase>

    fun findAllByStatusOrderByClosesAtAsc(status: CaseStatus): List<TribunalCase>

    fun findAllByStatusOrderByResolvedAtDesc(status: CaseStatus): List<TribunalCase>

    /**
     * One keyset page of the archive: resolved cases inside the window, newest
     * first, starting after the case the cursor names (EG-657).
     *
     * The tuple comparison is what makes a tie safe — two cases resolved in
     * the same instant are ordered by id, and the cursor carries both, so a
     * page boundary can never fall between two rows the next page then skips
     * or repeats. `:cursorAt` is bound as a timestamp rather than an Instant,
     * for the reason EG-633 documents.
     *
     * Every optional parameter is cast explicitly: `? IS NULL` over a bound
     * null has no type Postgres can infer, and it answers "could not determine
     * data type of parameter" rather than guessing — the same class of bug
     * these Postgres-backed tests were written for.
     */
    @Query(
        nativeQuery = true,
        value = """
            SELECT * FROM tribunal_cases c
             WHERE c.status = :status
               AND c.resolved_at IS NOT NULL
               AND (cast(:from AS timestamptz) IS NULL OR c.resolved_at >= cast(:from AS timestamptz))
               AND (cast(:to AS timestamptz) IS NULL OR c.resolved_at <= cast(:to AS timestamptz))
               AND (
                     cast(:cursorAt AS timestamptz) IS NULL
                  OR c.resolved_at < cast(:cursorAt AS timestamptz)
                  OR (c.resolved_at = cast(:cursorAt AS timestamptz) AND c.id < cast(:cursorId AS bigint))
               )
             ORDER BY c.resolved_at DESC, c.id DESC
             LIMIT :limit
        """,
    )
    fun findArchivePage(
        @Param("status") status: String,
        @Param("from") from: Timestamp?,
        @Param("to") to: Timestamp?,
        @Param("cursorAt") cursorAt: Timestamp?,
        @Param("cursorId") cursorId: Long?,
        @Param("limit") limit: Int,
    ): List<TribunalCase>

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

    @Query(
        """
        select c from TribunalCase c
        where c.gameId = :gameId
          and c.roundNumber = :roundNumber
          and c.status = com.playchess2earn.chess.tribunal.CaseStatus.RESOLVED
          and c.verdict = com.playchess2earn.chess.tribunal.Verdict.GUILTY
          and c.appealOfCaseId is null
          and c.overturnedAt is null
        order by c.resolvedAt asc
        """,
    )
    fun findStandingVerdictsOnRound(
        gameId: String,
        roundNumber: Int,
    ): List<TribunalCase>

    /**
     * Every case of [status] about [gameId], whichever round it names, appeals
     * included — an appeal row carries its original's game and round.
     *
     * Backs [RecordingReviewAdapter.sitsOnOpenPanel]. A case with no game
     * (chat abuse, a collusion finding not tied to one) never matches:
     * `game_id = ?` is never true of a NULL.
     */
    fun findAllByGameIdAndStatus(
        gameId: String,
        status: CaseStatus,
    ): List<TribunalCase>

    /**
     * Every case about any of [gameIds], whatever its status: the recording
     * retention sweep asks once per batch which of them a case still holds.
     * A case with no game is never among them, as above.
     */
    fun findAllByGameIdIn(gameIds: Collection<String>): List<TribunalCase>
}
