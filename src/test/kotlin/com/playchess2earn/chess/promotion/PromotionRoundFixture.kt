package com.playchess2earn.chess.promotion

import com.playchess2earn.chess.game.Game
import com.playchess2earn.chess.game.GameRound
import com.playchess2earn.chess.game.GameSide
import com.playchess2earn.chess.game.GameStatus
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.user.User
import jakarta.persistence.EntityManager
import java.math.BigDecimal
import java.time.Instant

/** Writes finished boards straight into `lobby`, `games` and `game_rounds` for the promotion SQL to read. */
class PromotionRoundFixture(
    private val entityManager: EntityManager,
) {
    fun board(
        gameId: String,
        white: User,
        black: User,
        endedAt: Instant,
        bet: BigDecimal = BigDecimal.ZERO,
        type: GameType = GameType.PUBLIC,
        halfMoves: Int = 60,
        status: GameStatus = GameStatus.RESIGN,
        annulledByCaseId: Long? = null,
    ) {
        val lobby =
            LobbyGame(
                id = gameId,
                bet = bet,
                timeLimit = GameTimeLimit.LIMITED,
                variant = GameVariant.CLASSIC,
                recordable = false,
                side = GameSideSelection.RANDOM,
                whitePlayer = white,
                blackPlayer = black,
                creatorNickname = white.nickname,
                type = type,
                creator = white,
            )

        entityManager.persist(lobby)

        val game =
            Game(
                id = gameId,
                lobby = lobby,
                allMoves = emptyList(),
                whitePlayerNickname = white.nickname,
                blackPlayerNickname = black.nickname,
                timeLimit = GameTimeLimit.LIMITED,
                status = status,
                winnerSide = GameSide.WHITE,
                currentRoundNumber = 1,
            )

        entityManager.persist(game)

        entityManager.persist(
            GameRound(
                gameId = gameId,
                number = 1,
                game = game,
                fen = "8/8/8/8/8/8/8/8 w - - 0 1",
                halfMoves = halfMoves,
                status = status,
                winnerSide = GameSide.WHITE,
                endedAt = endedAt,
            ).apply {
                whitePlayerId = white.id
                blackPlayerId = black.id
                whitePlayerNickname = white.nickname
                blackPlayerNickname = black.nickname
                this.annulledByCaseId = annulledByCaseId
            },
        )

        entityManager.flush()
    }
}
