package com.playchess2earn.chess.player

import com.playchess2earn.chess.game.Game
import com.playchess2earn.chess.game.GameSide
import com.playchess2earn.chess.game.GameStatus
import com.playchess2earn.chess.game.mirrorRound
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import jakarta.persistence.EntityManager
import java.math.BigDecimal
import java.util.Date

/**
 * The two rows every catalog query is built on — a lobby and the game that
 * shares its id — written straight through the entity manager.
 *
 * `settled` defaults to **false** on purpose. That is the state every deployment
 * is actually in while `money.enforce` is off, and a fixture that quietly set it
 * true would let a `settled IS TRUE` gate creep back in with the suite still
 * green.
 */
@Suppress("LongParameterList")
fun EntityManager.board(
    gameId: String,
    white: User,
    black: User,
    bet: BigDecimal = BigDecimal.ZERO,
    status: GameStatus = GameStatus.RESIGN,
    winner: GameSide? = null,
    stake: BigDecimal? = null,
    rake: BigDecimal? = null,
    settled: Boolean = false,
    settledAt: Date? = null,
    whiteRatingDelta: Int? = null,
    blackRatingDelta: Int? = null,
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
            type = GameType.PUBLIC,
            creator = white,
        )

    persist(lobby)

    persist(
        Game(
            id = gameId,
            lobby = lobby,
            allMoves = emptyList(),
            whitePlayerNickname = white.nickname,
            blackPlayerNickname = black.nickname,
            timeLimit = GameTimeLimit.LIMITED,
            status = status,
            winnerSide = winner,
            stakeAmount = stake,
            rakeAmount = rake,
            settled = settled,
            settledAt = settledAt,
            whiteRatingDelta = whiteRatingDelta,
            blackRatingDelta = blackRatingDelta,
        ),
    )

    flush()
    // The read models count rounds (EG-490); a single game is its round 1.
    mirrorRound(gameId)
}

fun catalogUser(
    nickname: String,
    rating: Int = 1500,
    title: String? = null,
    country: String? = null,
) = User(
    email = "$nickname@example.com",
    nickname = nickname,
    roles = listOf(UserRole.USER),
    rating = rating,
    title = title,
    country = country,
    enabled = true,
)
