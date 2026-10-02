package com.playchess2earn.chess.game

import com.playchess2earn.chess.game.dto.HeadToHeadDto
import com.playchess2earn.chess.game.dto.HeadToHeadRoundDto
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * How many past boards the panel lists.
 *
 * The header score counts every meeting; this bounds only what is drawn. Nine
 * rows fill the mockup's dropdown, and a pair with hundreds of shared boards
 * should not send them all to render a scrolling list nobody reaches the end
 * of.
 */
private const val LISTED_BOARDS = 20

/**
 * The head-to-head record between the two players at a board.
 *
 * Rows are boards, not matches: one `games` row is a match that may hold
 * several boards. Both totals — this match, and every meeting — count wins and
 * nothing else, through [SeriesScore], the definition the board's own score
 * uses (EG-445): a draw, a voided round and one a fair-play verdict annulled
 * count for nobody. Each listed board keeps its own result, ½ included, and an
 * annulled one is still listed, marked.
 *
 * Lives in `game` rather than in `rating` for the same reason
 * [ProfileStatsController] does: `game` already depends on `rating`, and the
 * other direction would close a module cycle.
 */
@Service
class HeadToHeadService(
    private val headToHeadRepository: HeadToHeadRepository,
) {
    @Transactional(readOnly = true)
    fun forGame(gameId: String): HeadToHeadDto {
        val seats = headToHeadRepository.findSeats(gameId) ?: return HeadToHeadDto()
        val whiteId = seats.whitePlayerId
        val blackId = seats.blackPlayerId

        // A seat is still empty (waiting room), so there is no pair to look up.
        if (whiteId == null || blackId == null) {
            return HeadToHeadDto(
                whiteNickname = seats.whiteNickname,
                blackNickname = seats.blackNickname,
            )
        }

        val outcomes = headToHeadRepository.findOutcomes(whiteId, blackId, GameStatus.FINISHED)
        val all = SeriesScore.winsByPlayer(outcomes.map { it.toRoundOutcome() })
        val match = SeriesScore.winsByPlayer(outcomes.filter { it.gameId == gameId }.map { it.toRoundOutcome() })

        val rounds =
            headToHeadRepository
                .findBoards(
                    whiteId,
                    blackId,
                    GameStatus.FINISHED,
                    PageRequest.of(0, LISTED_BOARDS),
                ).map { it.asWatchedSeats(whiteId) }

        return HeadToHeadDto(
            whiteNickname = seats.whiteNickname,
            blackNickname = seats.blackNickname,
            whiteScore = (all[whiteId] ?: 0).toDouble(),
            blackScore = (all[blackId] ?: 0).toDouble(),
            matchWhiteScore = match[whiteId] ?: 0,
            matchBlackScore = match[blackId] ?: 0,
            boards = outcomes.size,
            rounds = rounds,
        )
    }

    private fun HeadToHeadOutcome.toRoundOutcome() =
        RoundOutcome(status, winnerSide, whitePlayerId, blackPlayerId, isAnnulled = annulledByCaseId != null)

    /**
     * Re-expresses a past board from the seats of the game being watched.
     *
     * When the two played that board the other way round, white's column has to
     * show what this player did there — which is the black side of that row.
     */
    private fun HeadToHeadRound.asWatchedSeats(watchedWhiteId: Long): HeadToHeadRoundDto {
        val isAligned = whitePlayerId == watchedWhiteId
        val seatScore = scoreForWhiteSeat(winnerSide)

        return HeadToHeadRoundDto(
            gameId = gameId,
            roundNumber = roundNumber,
            playedAt = endedAt?.toEpochMilli(),
            whiteScore = if (isAligned) seatScore else 1.0 - seatScore,
            whiteRatingAfter = if (isAligned) whiteRatingAfter else blackRatingAfter,
            whiteRatingDelta = if (isAligned) whiteRatingDelta else blackRatingDelta,
            blackRatingAfter = if (isAligned) blackRatingAfter else whiteRatingAfter,
            blackRatingDelta = if (isAligned) blackRatingDelta else whiteRatingDelta,
            annulled = annulledByCaseId != null,
        )
    }

    /**
     * The board's own result for whoever sat white in it, in chess notation's
     * terms: a board with no winner is a draw — half a point on that board,
     * nothing in either total. The same reading `GameService.settleRating` gives
     * the Glicko-2 update, so the board here and the rating there never disagree.
     */
    private fun scoreForWhiteSeat(winnerSide: GameSide?): Double =
        when (winnerSide) {
            GameSide.WHITE -> 1.0
            GameSide.BLACK -> 0.0
            null -> 0.5
        }
}
