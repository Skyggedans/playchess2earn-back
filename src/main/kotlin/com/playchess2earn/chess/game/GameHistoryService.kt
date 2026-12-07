package com.playchess2earn.chess.game

import com.playchess2earn.chess.game.dto.GameHistoryDto
import com.playchess2earn.chess.money.FairPlayRefund
import com.playchess2earn.chess.money.FairPlayRefundRepository
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.chess.SpeedClassifier
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal

/**
 * A player's game history, as the profile's Games tab and activity feed read it:
 * a row per finished round (EG-490), each seen from the seat the player had in
 * it, with what that round moved for them.
 *
 * Three statements whatever its length: the rounds, the fair-play refunds for
 * their games, and which of those games the reader has bookmarked. A refund is
 * null for essentially every round ever played, and asking either question per
 * row would cost a round trip per round to say "no".
 */
@Service
class GameHistoryService(
    private val gameHistoryRepository: GameHistoryRepository,
    private val fairPlayRefundRepository: FairPlayRefundRepository,
    private val gameBookmarkRepository: GameBookmarkRepository,
) {
    @Transactional(readOnly = true)
    fun history(userId: Long): List<GameHistoryDto> {
        val rounds = gameHistoryRepository.findRoundsOfPlayer(userId, FINISHED)

        if (rounds.isEmpty()) return emptyList()

        val gameIds = rounds.map { it.gameId }.distinct()

        val refunds =
            refundsByRound(rounds, fairPlayRefundRepository.findAllByGameIdInAndVictimId(gameIds, userId))

        // Three statements whatever its length, not two: which of these games
        // the reader marked is one more `IN` over the same ids, and asking per
        // row would cost a round trip per round to say "no".
        val bookmarked = gameBookmarkRepository.findBookmarkedGameIds(userId, gameIds).toSet()

        return rounds.map { row ->
            val refund = refunds[row.gameId to row.roundNumber]
            val type = GameType.valueOf(row.gameType)

            GameHistoryDto(
                id = row.gameId,
                roundNumber = row.roundNumber,
                roundCount = row.roundCount,
                annulled = row.annulled,
                variant = GameVariant.valueOf(row.variant),
                speed = SpeedClassifier.classify(GameTimeLimit.valueOf(row.timeLimit), row.timeBase, row.timeIncrement),
                timeBase = row.timeBase,
                timeIncrement = row.timeIncrement,
                opponentNickname = row.opponentNickname,
                opponentRating = row.opponentRating,
                side = GameSide.valueOf(row.side),
                winnerSide = row.winnerSide?.let(GameSide::valueOf),
                ratingDelta = row.ratingDelta ?: 0,
                stake = row.bet,
                money = row.money,
                playedAt = row.playedAt,
                // `LobbyGame.isRated`, read off the row: a stake, or a tournament.
                isRated = row.bet > BigDecimal.ZERO || type == GameType.TOURNAMENT,
                isTournament = type == GameType.TOURNAMENT,
                tournamentName = row.tournamentName,
                isBookmarked = row.gameId in bookmarked,
                fairPlayRefund = refund?.refundedAmount,
                fairPlayCaseId = refund?.caseId,
                fairPlayRatingRestored = refund?.ratingRestored,
                fairPlayRefundPaidAt = refund?.paidAt?.time,
                opponentTitle = row.opponentTitle,
                opponentIsBot = row.opponentIsBot,
                finalFen = row.finalFen,
                lastMove = row.lastMove,
                moveCount = (row.plyCount + 1) / 2,
                conclusionReason = row.conclusionReason?.let(GameConclusionReason::valueOf),
            )
        }
    }

    /**
     * Marks [gameId] for [userId], or leaves the mark it already has.
     *
     * No check that the game exists or that the player sat in it: a bookmark
     * is a note to self with nothing at stake, the history it filters is this
     * player's own, and a row for a game they cannot see shows them nothing.
     */
    fun bookmark(userId: Long, gameId: String) {
        gameBookmarkRepository.insertIfAbsent(userId = userId, gameId = gameId)
    }

    /** Unmarks it. Unmarking one that is not marked is not an error. */
    @Transactional
    fun unbookmark(userId: Long, gameId: String) {
        gameBookmarkRepository.deleteByUserIdAndGameId(userId = userId, gameId = gameId)
    }

    /**
     * Each refund against the round its case named (EG-489). A refund paid
     * before cases named a round is on the game's latest settled round — the
     * one such a verdict refunded — or, with none settled on record, its latest.
     */
    private fun refundsByRound(
        rounds: List<HistoryRoundRow>,
        refunds: List<FairPlayRefund>,
    ): Map<Pair<String, Int>, FairPlayRefund> {
        if (refunds.isEmpty()) return emptyMap()

        val byGame = rounds.groupBy { it.gameId }

        return refunds
            .mapNotNull { refund ->
                val ofGame = byGame[refund.gameId].orEmpty()
                val round =
                    refund.roundNumber
                        ?: ofGame.filter { it.settled == true }.maxOfOrNull { it.roundNumber }
                        ?: ofGame.maxOfOrNull { it.roundNumber }

                round?.let { (refund.gameId to it) to refund }
            }.toMap()
    }

    private companion object {
        val FINISHED = GameStatus.FINISHED.map { it.name }
    }
}
