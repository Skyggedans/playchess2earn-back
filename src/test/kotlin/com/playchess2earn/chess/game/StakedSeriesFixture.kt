package com.playchess2earn.chess.game

import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.money.BalanceTransaction
import com.playchess2earn.chess.money.BalanceTxType
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import jakarta.persistence.EntityManager
import java.math.BigDecimal
import java.time.Instant
import java.util.Date

/**
 * Round 1 of [gameId], copied from its game row — what a single-round game's
 * history looks like, for the fixtures written before the read models counted
 * rounds (EG-490). [endedAt] defaults to the settlement, then the last update.
 */
fun EntityManager.mirrorRound(
    gameId: String,
    endedAt: Date? = null,
) {
    val game = find(Game::class.java, gameId)

    persist(
        GameRound(
            game = game,
            number = 1,
            status = game.status,
            winnerSide = game.winnerSide,
            whitePlayerId = game.lobby.whitePlayer?.id,
            blackPlayerId = game.lobby.blackPlayer?.id,
            whitePlayerNickname = game.whitePlayerNickname,
            blackPlayerNickname = game.blackPlayerNickname,
            whiteRatingDelta = game.whiteRatingDelta,
            blackRatingDelta = game.blackRatingDelta,
            stakeAmount = game.stakeAmount,
            rakeAmount = game.rakeAmount,
            settled = game.settled,
            settledAt = game.settledAt,
            endedAt =
                (endedAt ?: game.settledAt ?: game.updatedAt)
                    ?.takeIf { !game.status.isInProgress }
                    ?.toInstant(),
        ),
    )

    flush()
}

/**
 * Two players and four matches between them, written as the server leaves them:
 * the `games` row describing only the last round, the rounds keeping their own
 * seats, results and settlement, and the ledger holding what actually moved.
 *
 *  - [SERIES] — staked 10, escrowed, the colours swapping every round (EG-501):
 *    1. Zoe (white) beats Rook, settled: Zoe +9.50, Rook −10.
 *    2. Rook (white) and Zoe draw, settled: nothing moves.
 *    3. Zoe (white) aborts: CANCEL, the escrow returned.
 *    4. Rook (white) beats Zoe on time, settled — then a guilty verdict on case
 *       [ANNULLING_CASE] annuls it (EG-445): played, nobody's win or loss. Its
 *       money stands; the refund and the clawback are the case's own rows.
 *  - [PRE_V123] — staked 5, a series from before rounds kept their settlement:
 *    1. Rook (black) beats Zoe — no record on the round; the ledger moved
 *       (Rook +4.75, Zoe −5), as only a lobby's first round escrowed then.
 *    2. Zoe (black) beats Rook — the record V123 copied off the game row,
 *       unsettled, and nothing in the ledger.
 *  - [UNENFORCED] — staked 20 with `money.enforce` off, at 02:30 UTC: Zoe
 *    (white) wins; the record says what it was played for, the ledger nothing.
 *  - [CASUAL] — no stake: Zoe (black) wins.
 *
 * Zoe, round by round: W D (CANCEL) A · L W · W · W — 7 rounds played,
 * 4 won, 1 drawn, 1 lost, 1 annulled; money −0.50, −5, +19, 0 = +13.50.
 * Rook: L D (CANCEL) A · W L · L · L — 1 won, 1 drawn, 4 lost, 1 annulled;
 * money −0.50, +4.75, −20, 0 = −15.75.
 *
 * The `games` rows alone tell a different story — four games, Zoe losing the
 * series and winning the old one — which is what the read models used to count.
 */
class StakedSeriesFixture(
    private val entityManager: EntityManager,
) {
    lateinit var zoe: User
    lateinit var rook: User

    fun build(): StakedSeriesFixture {
        zoe = user("zugzwang_zoe")
        rook = user("rook_lift")

        series()
        preV123()
        unenforced()
        casual()

        entityManager.flush()
        entityManager.clear()

        return this
    }

    private fun series() {
        val game =
            game(
                SERIES,
                bet = "10",
                current = 4,
                // As round 4 left it: Rook white, Rook's win, its settlement.
                seats = rook to zoe,
                status = GameStatus.TIMEOUT,
                winner = GameSide.WHITE,
                stake = "10",
                rake = "0.50",
                settled = true,
                durationMs = 600_000,
            )

        round(game, 1, zoe to rook, GameStatus.RESIGN, GameSide.WHITE, "2026-08-18T10:00:00Z", "10", "0.50", true, 8 to -8)
        escrow(SERIES, "10")
        result(SERIES, winner = zoe, loser = rook, stake = "10", rake = "0.50")

        round(game, 2, rook to zoe, GameStatus.DRAW, null, "2026-08-18T10:20:00Z", "10", "0.00", true, 1 to -1)
        escrow(SERIES, "10")

        // An abort stamps the refund: a record, settled, no winner.
        round(game, 3, zoe to rook, GameStatus.CANCEL, null, "2026-08-18T10:40:00Z", "10", "0.00", true, null)
        escrow(SERIES, "10")

        round(
            game,
            4,
            rook to zoe,
            GameStatus.TIMEOUT,
            GameSide.WHITE,
            "2026-08-18T11:00:00Z",
            "10",
            "0.50",
            true,
            6 to -6,
            annulledBy = ANNULLING_CASE,
        )
        escrow(SERIES, "10")
        result(SERIES, winner = rook, loser = zoe, stake = "10", rake = "0.50")

        // The verdict's money is the case's, not the game's.
        ledger(zoe, BalanceTxType.FAIRPLAY_REFUND, "10.50", MoneyService.REF_TRIBUNAL_CASE, ANNULLING_CASE.toString())
        ledger(rook, BalanceTxType.FAIRPLAY_CLAWBACK, "-9.50", MoneyService.REF_TRIBUNAL_CASE, ANNULLING_CASE.toString())
    }

    private fun preV123() {
        val game =
            game(
                PRE_V123,
                bet = "5",
                current = 2,
                seats = rook to zoe,
                status = GameStatus.FINISH,
                winner = GameSide.BLACK,
                stake = "5",
                rake = "0.25",
                settled = false,
                durationMs = 300_000,
            )

        round(game, 1, zoe to rook, GameStatus.RESIGN, GameSide.BLACK, "2026-08-19T09:00:00Z", null, null, null, null)
        escrow(PRE_V123, "5")
        result(PRE_V123, winner = rook, loser = zoe, stake = "5", rake = "0.25")

        round(game, 2, rook to zoe, GameStatus.FINISH, GameSide.BLACK, "2026-08-19T09:30:00Z", "5", "0.25", false, null)
    }

    private fun unenforced() {
        val game =
            game(
                UNENFORCED,
                bet = "20",
                current = 1,
                seats = zoe to rook,
                status = GameStatus.RESIGN,
                winner = GameSide.WHITE,
                stake = "20",
                rake = "1.00",
                settled = false,
                durationMs = 200_000,
            )

        round(game, 1, zoe to rook, GameStatus.RESIGN, GameSide.WHITE, "2026-08-20T02:30:00Z", "20", "1.00", false, 10 to -10)
    }

    private fun casual() {
        val game =
            game(
                CASUAL,
                bet = "0",
                current = 1,
                seats = rook to zoe,
                status = GameStatus.FINISH,
                winner = GameSide.BLACK,
                stake = null,
                rake = null,
                settled = null,
                durationMs = 100_000,
            )

        round(game, 1, rook to zoe, GameStatus.FINISH, GameSide.BLACK, "2026-08-20T12:00:00Z", null, null, null, null)
    }

    // ---------------------------------------------------------------- writers

    private fun user(nickname: String): User =
        User(
            email = "$nickname@example.com",
            nickname = nickname,
            roles = listOf(UserRole.USER),
            enabled = true,
        ).also { entityManager.persist(it) }

    @Suppress("LongParameterList")
    private fun game(
        id: String,
        bet: String,
        current: Int,
        seats: Pair<User, User>,
        status: GameStatus,
        winner: GameSide?,
        stake: String?,
        rake: String?,
        settled: Boolean?,
        durationMs: Long,
    ): Game {
        val lobby =
            LobbyGame(
                id = id,
                bet = BigDecimal(bet),
                time = 300_000,
                timeIncrement = 0,
                timeLimit = GameTimeLimit.LIMITED,
                variant = GameVariant.CLASSIC,
                recordable = false,
                side = GameSideSelection.RANDOM,
                whitePlayer = seats.first,
                blackPlayer = seats.second,
                creatorNickname = zoe.nickname,
                type = GameType.PUBLIC,
                creator = zoe,
            )

        entityManager.persist(lobby)

        val game =
            Game(
                id = id,
                lobby = lobby,
                allMoves = emptyList(),
                whitePlayerNickname = seats.first.nickname,
                blackPlayerNickname = seats.second.nickname,
                timeLimit = GameTimeLimit.LIMITED,
                status = status,
                winnerSide = winner,
                currentRoundNumber = current,
                stakeAmount = stake?.let(::BigDecimal),
                rakeAmount = rake?.let(::BigDecimal),
                settled = settled,
                settledAt = stake?.let { Date() },
                durationMs = durationMs,
            )

        entityManager.persist(game)
        entityManager.flush()

        return game
    }

    @Suppress("LongParameterList")
    private fun round(
        game: Game,
        number: Int,
        seats: Pair<User, User>,
        status: GameStatus,
        winner: GameSide?,
        endedAt: String,
        stake: String?,
        rake: String?,
        settled: Boolean?,
        ratings: Pair<Int, Int>?,
        annulledBy: Long? = null,
    ) {
        val ended = Instant.parse(endedAt)

        entityManager.persist(
            GameRound(
                game = game,
                number = number,
                status = status,
                winnerSide = winner,
                whitePlayerId = seats.first.id,
                blackPlayerId = seats.second.id,
                whitePlayerNickname = seats.first.nickname,
                blackPlayerNickname = seats.second.nickname,
                whiteRatingDelta = ratings?.first,
                blackRatingDelta = ratings?.second,
                stakeAmount = stake?.let(::BigDecimal),
                rakeAmount = rake?.let(::BigDecimal),
                settled = settled,
                settledAt = stake?.let { Date.from(ended) },
                endedAt = ended,
                annulledByCaseId = annulledBy,
            ),
        )
    }

    /** Both stakes escrowed and returned, as `MoneyService.settle` releases them first. */
    private fun escrow(
        gameId: String,
        stake: String,
    ) {
        listOf(zoe, rook).forEach { player ->
            ledger(player, BalanceTxType.GAME_RESERVE, "-$stake", MoneyService.REF_LOBBY_GAME, gameId)
            ledger(player, BalanceTxType.GAME_RESERVE_RELEASE, stake, MoneyService.REF_LOBBY_GAME, gameId)
        }
    }

    /** The two rows `MoneyService.settle` posts for a decisive result. */
    private fun result(
        gameId: String,
        winner: User,
        loser: User,
        stake: String,
        rake: String,
    ) {
        ledger(loser, BalanceTxType.GAME_LOSS, "-$stake", MoneyService.REF_LOBBY_GAME, gameId)
        ledger(
            winner,
            BalanceTxType.GAME_WIN,
            BigDecimal(stake).subtract(BigDecimal(rake)).toPlainString(),
            MoneyService.REF_LOBBY_GAME,
            gameId,
        )
    }

    private fun ledger(
        user: User,
        type: BalanceTxType,
        amount: String,
        referenceType: String,
        referenceId: String,
    ) {
        entityManager.persist(
            BalanceTransaction(
                user = user,
                type = type,
                amount = BigDecimal(amount),
                balanceAfter = BigDecimal.ZERO,
                referenceType = referenceType,
                referenceId = referenceId,
            ),
        )
    }

    companion object {
        const val SERIES = "series01"
        const val PRE_V123 = "prev123a"
        const val UNENFORCED = "unenforc"
        const val CASUAL = "casual01"
        const val ANNULLING_CASE = 77L

        /** Monday of the week every round here was played in. */
        val WEEK_START: Instant = Instant.parse("2026-08-17T00:00:00Z")
        val WEEK_END: Instant = Instant.parse("2026-08-24T00:00:00Z")

        val FINISHED_NAMES = GameStatus.FINISHED.map { it.name }
    }
}
