package com.playchess2earn.chess.game

import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.lobby.LobbyGameStatus
import com.playchess2earn.chess.lobby.LobbyRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional


/**
 * Who is sitting at a table — whether or not a game has actually started.
 *
 * A table waiting for an opponent has **no `games` row at all**: it is still a
 * lobby entry, and the frame clients see is assembled on the fly by
 * [GameService.getEphemeralGameState]. So every caller that reasoned about a
 * table by loading `games` silently treated an open table as a table that does
 * not exist — the spectator list stayed empty, and the SEO shell answered
 * "Game not found" for the very link the waiting room hands out.
 *
 * This resolves both shapes behind one id ([Game.id] is `@MapsId` off its lobby,
 * so the two share it) and hands back primitives, so modules that depend on
 * `game` can ask the question without also depending on `lobby`.
 */
@Service
class GameTableService(
    private val gameRepository: GameRepository,
    private val lobbyRepository: LobbyRepository,
) {
    /**
     * Seats at [gameId], or null when neither a game nor an open table exists.
     *
     * While waiting, exactly one seat is filled and never zero: the lobby picks
     * the creator's side when the table is created.
     */
    @Transactional(readOnly = true)
    fun seatsOf(gameId: String): TableSeats? {
        gameRepository.findById(gameId).orElse(null)?.let {
            return TableSeats(
                gameId = it.id,
                whiteNickname = it.whitePlayerNickname,
                blackNickname = it.blackPlayerNickname,
                recordable = it.lobby.recordable,
                isWaiting = false,
            )
        }

        return openTableOf(gameId)?.let {
            TableSeats(
                gameId = it.id,
                whiteNickname = it.whitePlayer?.nickname,
                blackNickname = it.blackPlayer?.nickname,
                recordable = it.recordable,
                isWaiting = true,
            )
        }
    }

    /**
     * The still-open lobby entry behind [gameId], or null once a game exists for
     * it (or if it was never a table at all).
     *
     * For callers inside this module that need more of the table than [seatsOf]
     * carries — the stake, the time control, when it opened.
     */
    @Transactional(readOnly = true)
    fun openTableOf(gameId: String): LobbyGame? =
        lobbyRepository
            .findById(gameId)
            .orElse(null)
            ?.takeIf { it.status == LobbyGameStatus.WAIT }
}

/**
 * The players at a table, reduced to primitives so `spectator`, `seo` and the
 * rest can read it without taking a dependency on `lobby`.
 */
data class TableSeats(
    val gameId: String,
    val whiteNickname: String?,
    val blackNickname: String?,
    val recordable: Boolean,
    /** No `games` row yet — the table is still open for a second player. */
    val isWaiting: Boolean,
)
