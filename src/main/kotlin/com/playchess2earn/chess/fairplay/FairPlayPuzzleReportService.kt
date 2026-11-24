package com.playchess2earn.chess.fairplay

import com.playchess2earn.chess.game.GameSide
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.chess.Speed
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.util.Date

/**
 * What the puzzle module found about one player in one paid session (EG-818).
 *
 * [reasons] are the puzzle risk reasons' names; [detailsJson] the measurements
 * behind the score, for the moderator who reads it.
 */
data class PuzzleFairPlayEvidence(
    val sessionId: String,
    val seat: Int,
    val userId: Long,
    val nickname: String,
    val stake: BigDecimal?,
    val risk: Double,
    val reasons: List<String>,
    /** The report holds the player's payouts until then; null holds nothing. */
    val heldUntil: Date?,
    val detailsJson: String?,
)

/**
 * Paid puzzle evidence in `fairplay_reports` (EG-818).
 *
 * The same table as the game detector's reports, so a moderator reads both in
 * one dossier and the payout hold and the Tribunal work on both — but marked
 * [FairPlayReportSource.PUZZLE], and every game window and count reads GAME
 * rows only. A puzzle session is not a chess game: averaged into a game
 * window it would read as one, and counted on the anti-cheat card it would
 * claim a board nobody played.
 *
 * One report per player per session, keyed `puzzle:<session id>` and the seat:
 * a session scored twice keeps the latest reading.
 */
@Service
class FairPlayPuzzleReportService(
    private val reportRepository: FairPlayReportRepository,
) {
    @Transactional
    fun record(evidence: PuzzleFairPlayEvidence) {
        val id = FairPlayReportId(gameIdOf(evidence.sessionId), evidence.seat, GameSide.WHITE)
        val report =
            reportRepository.findById(id).orElse(null)
                ?: FairPlayReport(
                    gameId = id.gameId,
                    roundNumber = id.roundNumber,
                    side = id.side,
                    nickname = evidence.nickname,
                    // Puzzles are standard chess; the speed is a placeholder the
                    // game windows never see, because they read GAME rows only.
                    variant = GameVariant.CLASSIC,
                    speed = Speed.BLITZ,
                    source = FairPlayReportSource.PUZZLE,
                )

        report.nickname = evidence.nickname
        report.userId = evidence.userId
        report.staked = true
        report.stake = evidence.stake
        report.risk = evidence.risk
        report.insufficient = false
        report.reason = evidence.reasons.joinToString(",").take(REASON_LENGTH)
        report.detailsJson = evidence.detailsJson
        report.heldUntil = evidence.heldUntil
        report.clearedAt = null
        report.engine = PUZZLE_ENGINE

        val _ = reportRepository.save(report)
    }

    /** Whether a puzzle report still holds [userId]'s payouts. */
    @Transactional(readOnly = true)
    fun isHeld(userId: Long): Boolean = reportRepository.existsPuzzleHold(userId, Date())

    /**
     * A person looked and cleared it — a payout review approved — so the
     * report stops holding the player's payouts. The evidence stays.
     */
    @Transactional
    fun clear(
        sessionId: String,
        userId: Long,
    ) {
        reportRepository
            .findByGameId(gameIdOf(sessionId))
            .filter { it.userId == userId && it.clearedAt == null }
            .forEach {
                it.clearedAt = Date()

                val _ = reportRepository.save(it)
            }
    }

    /** A player's puzzle reports, newest first, for the dossier. */
    @Transactional(readOnly = true)
    fun reportsFor(nickname: String): List<FairPlayReport> =
        reportRepository.findTop24ByNicknameAndSourceOrderByCreatedAtDesc(nickname, FairPlayReportSource.PUZZLE)

    companion object {
        /** The `game_id` a puzzle session's reports are filed under. */
        fun gameIdOf(sessionId: String): String = "puzzle:$sessionId"

        /** What [FairPlayReport.engine] says for a report no engine wrote. */
        const val PUZZLE_ENGINE = "puzzle-stats"

        private const val REASON_LENGTH = 255
    }
}
