package com.playchess2earn.chess.puzzle

import com.playchess2earn.chess.puzzle.dto.PuzzleModeDto
import com.playchess2earn.chess.puzzle.dto.PuzzleMoveResultDto
import com.playchess2earn.chess.puzzle.dto.PuzzlePlayerDto
import com.playchess2earn.chess.puzzle.dto.PuzzleServeDto
import com.playchess2earn.chess.puzzle.dto.PuzzleSessionDto
import com.playchess2earn.chess.user.User
import org.springframework.stereotype.Component
import java.time.Instant

/**
 * Builds the DTOs the client sees.
 *
 * Written by hand rather than with MapStruct because the mapping is where the
 * withholding happens — the solution, the Lichess id and the source game URL are
 * dropped here, and a theme is suppressed while a staked puzzle is unsolved. A
 * generated field-by-field mapper would quietly copy them the moment someone
 * added a field.
 */
@Component
class PuzzleMapper(
    private val properties: PuzzleProperties,
    private val ratingService: PuzzleRatingService,
) {
    /**
     * One puzzle as the solver sees it.
     *
     * [PuzzleServeDto.theme] is null while a staked session is in flight:
     * "Back rank" names the move. It comes back in the move result once the
     * puzzle is over.
     */
    fun toServeDto(
        attempt: PuzzleAttempt,
        session: PuzzleSession,
    ): PuzzleServeDto {
        val puzzle = attempt.puzzle
        val isPending = attempt.result == PuzzleAttemptResult.PENDING
        // The disguised position (EG-817): the bank's FEN never reaches a paid solver.
        val fen = attempt.servedFen

        return PuzzleServeDto(
            ordinal = attempt.ordinal,
            fen = fen,
            sideToMove = sideToMove(fen),
            rating = puzzle.rating,
            moveCount = puzzle.solverMoveCount,
            ply = attempt.ply,
            theme = if (session.stake.signum() > 0 && isPending) null else puzzle.primaryTheme,
            servedAt = attempt.servedAt.toEpochMilli(),
        )
    }

    /**
     * Every player's puzzle rating is read in one query for the whole field,
     * so a race of eight costs the same as a duel.
     */
    fun toSessionDto(
        session: PuzzleSession,
        players: List<PuzzleSessionPlayer>,
        viewer: User,
        current: PuzzleAttempt?,
    ): PuzzleSessionDto {
        val ratings = ratingService.ratingsOf(players.mapNotNull { it.user.id })

        return PuzzleSessionDto(
            id = session.id,
            mode = session.mode,
            status = session.status,
            stake = session.stake,
            pot = session.pot,
            seats = session.seats,
            targetSolves = session.targetSolves,
            maxMisses = properties.modeOrNull(session.mode)?.maxMisses,
            deadlineAt = session.deadlineAt?.toEpochMilli(),
            startsAt = session.startedAt?.toEpochMilli(),
            serverNow = Instant.now().toEpochMilli(),
            players = players.map { toPlayerDto(it, viewer, ratings[it.user.id]) },
            current = current?.let { toServeDto(it, session) },
            ratingDelta = players.firstOrNull { it.user.id == viewer.id }?.let(::ratingDelta),
            splitBps = splitBps(session.mode),
        )
    }

    private fun toPlayerDto(
        player: PuzzleSessionPlayer,
        viewer: User,
        rating: Int?,
    ): PuzzlePlayerDto =
        PuzzlePlayerDto(
            nickname = player.user.nickname,
            avatarUrl = player.user.avatarUrl,
            score = player.score,
            solved = player.solved,
            misses = player.misses,
            combo = player.combo,
            place = player.place,
            outcome = player.outcome,
            payout = player.payout,
            isYou = player.user.id == viewer.id,
            rating = rating,
            title = player.user.verifiedTitle(),
            finished = player.finishedAt != null,
            payoutStatus = player.payoutStatus,
        )

    fun toMoveResult(
        isCorrect: Boolean,
        attempt: PuzzleAttempt?,
        player: PuzzleSessionPlayer,
        fen: String?,
        replyUci: String?,
        next: PuzzleServeDto?,
        session: PuzzleSessionDto?,
    ): PuzzleMoveResultDto {
        val isOver = attempt != null && attempt.result != PuzzleAttemptResult.PENDING

        return PuzzleMoveResultDto(
            correct = isCorrect,
            replyUci = replyUci,
            fen = fen,
            solved = attempt?.result == PuzzleAttemptResult.SOLVED,
            result = attempt?.result ?: PuzzleAttemptResult.PENDING,
            points = attempt?.points ?: 0,
            score = player.score,
            solvedCount = player.solved,
            misses = player.misses,
            combo = player.combo,
            // Safe to reveal now: the puzzle is finished either way.
            theme = if (isOver) attempt.puzzle.primaryTheme else null,
            next = next,
            session = session,
        )
    }

    /**
     * A mode's terms plus whether it can be entered.
     *
     * [isPaidEnabled] is decided once by the caller from the module switch AND
     * `money.enforce`: offering a staked mode while nothing actually moves would
     * put "escrowed stake · instant payout" on screen over a no-op.
     *
     * [popular] is the measured set from `PuzzlePopularityCache`, read once by
     * the caller for all modes; membership is the whole of the badge.
     */
    fun toModeDto(
        mode: PuzzleMode,
        isPaidEnabled: Boolean,
        popular: Set<PuzzleMode>,
    ): PuzzleModeDto {
        val terms = properties.modeOrNull(mode)

        return PuzzleModeDto(
            key = mode,
            seats = terms?.seats ?: 1,
            stakes = terms?.stakes.orEmpty(),
            rakeBps = terms?.rakeBps ?: 0,
            durationSecs = terms?.durationSecs,
            targetSolves = terms?.targetSolves,
            multiplierBps = terms?.multiplierBps,
            available = terms != null && (!mode.isPaid || isPaidEnabled),
            popular = mode in popular,
            splitBps = splitBps(mode),
        )
    }

    /**
     * The split `PuzzleSettlementService` pays a ranked field by, read from the
     * same configured terms so what the rail prints is what the podium is paid.
     * An empty split is no split: the mode does not rank a field.
     */
    private fun splitBps(mode: PuzzleMode): List<Int>? = properties.modeOrNull(mode)?.splitBps?.takeIf { it.isNotEmpty() }

    private fun ratingDelta(player: PuzzleSessionPlayer): Int? {
        val before = player.ratingBefore ?: return null
        val after = player.ratingAfter ?: return null

        return Math.round(after - before).toInt()
    }

    /** The FEN's active-colour field, as the client's board orientation needs it. */
    private fun sideToMove(fen: String): String = if (fen.split(' ').getOrNull(1) == "b") "black" else "white"
}

/**
 * The title a puzzle card may print beside a puzzle rating: the verified one,
 * never the tier a chess rating earns, and nothing for a blank column.
 */
internal fun User.verifiedTitle(): String? = title?.takeIf { it.isNotBlank() }
