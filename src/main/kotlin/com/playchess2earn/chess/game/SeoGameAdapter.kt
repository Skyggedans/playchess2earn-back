package com.playchess2earn.chess.game

import com.playchess2earn.chess.seo.SeoGameProvider
import com.playchess2earn.chess.seo.SeoGameSummary
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.SpeedClassifier
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Component
import java.math.BigDecimal


/**
 * Supplies the `seo` module's game view from the `game` module, mapping
 * `game`-internal types (`GameSide`, `GameStatus`) down to primitives so `seo`
 * stays free of a dependency on `game` (the port lives in `seo`; this adapter,
 * in `game`, may depend on `seo`).
 */
@Component
class SeoGameAdapter(
    private val gameRepository: GameRepository,
    private val gameRoundRepository: GameRoundRepository,
    private val gameTableService: GameTableService,
) : SeoGameProvider {
    override fun summaryById(id: String): SeoGameSummary? {
        val game = gameRepository.findById(id).orElse(null)
            ?: return openTableSummary(id)

        val lobby = game.lobby
        // Mirrors GameService.settleRating: a tournament game is rated on its
        // origin, not on a bet it never carried.
        val rated = (lobby.bet > BigDecimal.ZERO || lobby.type == GameType.TOURNAMENT) &&
            lobby.whitePlayer != null &&
            lobby.blackPlayer != null

        // A game is described by its latest round with a result (EG-490), with
        // that round's own seats and moves: the row is the round being played
        // now — "*" all through a rematch, and CANCEL for good after a voided
        // last round — and every rematch swaps the colours (EG-501).
        gameRoundRepository.findFirstByGameIdAndStatusInOrderByNumberDesc(id, GameStatus.FINISHED)?.let { round ->
            val seats = round.seats

            return SeoGameSummary(
                id = game.id,
                whiteNickname = seats.whiteNickname,
                blackNickname = seats.blackNickname,
                resultText = resultText(round.winnerSide),
                variant = lobby.variant,
                speed = SpeedClassifier.classify(lobby.timeLimit, lobby.time, lobby.timeIncrement),
                sans = round.sans,
                finished = true,
                rated = rated,
                waiting = false,
                stake = lobby.bet,
                createdAt = game.createdAt?.toInstant(),
            )
        }

        return SeoGameSummary(
            id = game.id,
            whiteNickname = game.whitePlayerNickname,
            blackNickname = game.blackPlayerNickname,
            resultText = resultText(game),
            variant = lobby.variant,
            speed = SpeedClassifier.classify(lobby.timeLimit, lobby.time, lobby.timeIncrement),
            sans = game.sans,
            finished = game.status in GameStatus.FINISHED,
            rated = rated,
            waiting = false,
            stake = lobby.bet,
            createdAt = game.createdAt?.toInstant(),
        )
    }

    /**
     * A table still waiting for an opponent. It has no `games` row, so without
     * this every invite link pasted into a chat renders "this game does not
     * exist" — for the one link the waiting room exists to hand out.
     *
     * Never [rated]: one seat is empty, so the head keeps it out of the index.
     * That does not suppress the card; the title and description still render,
     * which is the whole point.
     */
    private fun openTableSummary(id: String): SeoGameSummary? {
        val lobby = gameTableService.openTableOf(id) ?: return null

        return SeoGameSummary(
            id = lobby.id,
            whiteNickname = lobby.whitePlayer?.nickname,
            blackNickname = lobby.blackPlayer?.nickname,
            resultText = "*",
            variant = lobby.variant,
            speed = SpeedClassifier.classify(lobby.timeLimit, lobby.time, lobby.timeIncrement),
            sans = null,
            finished = false,
            rated = false,
            waiting = true,
            stake = lobby.bet,
            createdAt = lobby.createdAt?.toInstant(),
        )
    }

    override fun finishedRatedIds(page: Int, size: Int): List<String> =
        gameRepository.findFinishedRatedIds(GameStatus.FINISHED, PageRequest.of(page, size))

    override fun countFinishedRated(): Long =
        gameRepository.countFinishedRated(GameStatus.FINISHED)

    /** A game with no round on record — one older than the rounds — read off its own row. */
    private fun resultText(game: Game): String = if (game.status in GameStatus.FINISHED) resultText(game.winnerSide) else "*"

    private fun resultText(winner: GameSide?): String =
        when (winner) {
            GameSide.WHITE -> "1-0"
            GameSide.BLACK -> "0-1"
            null -> "½-½"
        }
}
