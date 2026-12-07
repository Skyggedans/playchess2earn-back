package com.playchess2earn.chess.bot

import com.playchess2earn.chess.game.Game
import com.playchess2earn.chess.game.GameMove
import com.playchess2earn.chess.game.GameSide
import com.playchess2earn.chess.game.GameStatus
import com.playchess2earn.chess.game.copy
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import java.math.BigDecimal
import java.time.Duration

/** The claims in memory: what Redis's SET NX gives the bots, without Redis. */
class FakeBotClaims : BotClaims {
    val held = mutableSetOf<String>()

    override fun claim(
        key: String,
        ttl: Duration,
    ): Boolean = held.add(key)

    override fun release(key: String) {
        held.remove(key)
    }
}

val zoe = User(id = 3L, email = "zoe@example.com", nickname = "zoe", roles = listOf(UserRole.USER))

fun botUser(level: BotLevel): User =
    User(
        id = 100L + level.ordinal,
        email = "${level.nickname}@bots.invalid",
        nickname = level.nickname,
        roles = listOf(UserRole.USER, UserRole.BOT),
        rating = level.rating,
    )

/**
 * A board between [white] and [black], with [sans] already played from the
 * start in round [round], the last of them at [lastMoveAt].
 */
fun botBoard(
    white: User,
    black: User,
    sans: List<Pair<String, String>> = emptyList(),
    status: GameStatus = if (sans.size >= 2) GameStatus.PROGRESS else GameStatus.START,
    timeLimit: GameTimeLimit = GameTimeLimit.LIMITED,
    clockMs: Int = 300_000,
    lastMoveAt: Long = 0L,
    offerNickname: String? = null,
    offerId: String? = null,
    rematchOffered: Boolean? = null,
    round: Int = 1,
    fen: String? = null,
): Game {
    val game =
        Game(
            id = "g1",
            lobby =
                LobbyGame(
                    id = "g1",
                    bet = BigDecimal.ZERO,
                    timeLimit = timeLimit,
                    time = clockMs,
                    timeIncrement = 3_000,
                    variant = GameVariant.CLASSIC,
                    recordable = false,
                    side = GameSideSelection.WHITE,
                    creatorNickname = white.nickname,
                    type = GameType.CHALLENGE,
                    creator = white,
                    whitePlayer = white,
                    blackPlayer = black,
                ),
            allMoves = emptyList(),
            timeLimit = timeLimit,
            status = status,
            currentSide = if (sans.size % 2 == 0) GameSide.WHITE else GameSide.BLACK,
            fen = fen,
            whitePlayerNickname = white.nickname,
            blackPlayerNickname = black.nickname,
            whitePlayerTime = clockMs,
            blackPlayerTime = clockMs,
            offerNickname = offerNickname,
            offerId = offerId,
            rematchOffered = rematchOffered,
            currentRoundNumber = round,
        )

    return game.copy(
        allMoves =
            sans.mapIndexed { index, (uci, san) ->
                GameMove(
                    gameId = "g1",
                    roundNumber = round,
                    number = index + 1,
                    game = game,
                    fromSquare = uci.take(2),
                    toSquare = uci.substring(2, 4),
                    piece = 'P',
                    san = san,
                    uci = uci,
                    side = if (index % 2 == 0) GameSide.WHITE else GameSide.BLACK,
                    time = lastMoveAt,
                    whitePlayerTime = clockMs,
                    blackPlayerTime = clockMs,
                )
            },
    )
}
