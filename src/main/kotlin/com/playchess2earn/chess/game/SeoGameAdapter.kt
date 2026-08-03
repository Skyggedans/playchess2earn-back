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
) : SeoGameProvider {
    override fun summaryById(id: String): SeoGameSummary? {
        val game = gameRepository.findById(id).orElse(null) ?: return null

        val lobby = game.lobby
        // Mirrors GameService.settleRating: a tournament game is rated on its
        // origin, not on a bet it never carried.
        val rated = (lobby.bet > BigDecimal.ZERO || lobby.type == GameType.TOURNAMENT) &&
            lobby.whitePlayer != null &&
            lobby.blackPlayer != null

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
            createdAt = game.createdAt?.toInstant(),
        )
    }

    override fun finishedRatedIds(page: Int, size: Int): List<String> =
        gameRepository.findFinishedRatedIds(GameStatus.FINISHED, PageRequest.of(page, size))

    override fun countFinishedRated(): Long =
        gameRepository.countFinishedRated(GameStatus.FINISHED)

    private fun resultText(game: Game): String = when {
        game.status !in GameStatus.FINISHED -> "*"
        game.winnerSide == GameSide.WHITE -> "1-0"
        game.winnerSide == GameSide.BLACK -> "0-1"
        else -> "½-½"
    }
}
