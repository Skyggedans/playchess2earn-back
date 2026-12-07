package com.playchess2earn.chess.bot

import com.playchess2earn.chess.game.Game
import com.playchess2earn.chess.game.GameAction
import com.playchess2earn.chess.game.GameInteraction
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.game.GameService
import com.playchess2earn.chess.game.GameSide
import com.playchess2earn.chess.game.GameStatus
import com.playchess2earn.chess.game.dto.StompGameInteractionDto
import com.playchess2earn.chess.game.dto.StompGameMoveDto
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.isBot
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.stereotype.Service
import java.time.Duration
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException

/**
 * The bots' hand on the board (EG-882), driven by [BotSchedule]'s tick.
 *
 * Every tick it declines each draw, takeback and rematch a human has offered
 * a bot, then plays each bot's turn whose pause ([BotThinkTime]) has run. A
 * move is played as the seat's own user through [GameService.moveAs], naming
 * its ply and round, so it meets every rule a player's move does and a copy
 * can never land twice. Each turn and each answer is claimed first
 * ([BotClaims]) — two ticks, or two replicas, act on it once — and the work
 * runs off the tick on the bots' own pool, so a slow engine holds no
 * scheduler thread. A move the game refuses lets the claim go, and the next
 * tick tries again.
 *
 * A bot never resigns, and never goes offline: it has no session to lose, so
 * no disconnect window is ever armed against it, and its first move comes
 * well inside the first-move window.
 */
@Service
class BotPlayer(
    private val gameRepository: GameRepository,
    private val gameService: GameService,
    private val botEngine: BotEngine,
    private val claims: BotClaims,
    private val properties: BotProperties,
    private val executor: Executor,
    private val now: () -> Long,
) {
    @Autowired
    constructor(
        gameRepository: GameRepository,
        gameService: GameService,
        botEngine: BotEngine,
        claims: BotClaims,
        properties: BotProperties,
        @Qualifier(BotConfig.BOT_EXECUTOR) executor: Executor,
    ) : this(gameRepository, gameService, botEngine, claims, properties, executor, System::currentTimeMillis)

    fun tick() {
        if (!properties.enabled) return

        answerOffers()
        playTurns()
    }

    private fun answerOffers() {
        gameRepository.findAwaitingBotAnswer(OFFERS).forEach { game ->
            val bot = answeringSeat(game) ?: return@forEach
            val decline = declineOf(game) ?: return@forEach
            val key = "$ANSWER_CLAIM::${game.id}::${game.currentRoundNumber}::${game.offerId ?: game.offerNickname}"

            if (!claims.claim(key, CLAIM_TTL)) return@forEach

            dispatch(key) { gameService.processInteractionAs(bot, game.id, decline) }
        }
    }

    private fun playTurns() {
        val moment = now()

        gameRepository.findAwaitingBotMove(MOVABLE).forEach { game ->
            val bot = seatOnMove(game) ?: return@forEach
            val round = game.currentRoundNumber
            val ply = game.moves.size + 1

            if (moment < dueAt(game, bot, ply)) return@forEach

            val key = "$MOVE_CLAIM::${game.id}::$round::$ply"

            if (!claims.claim(key, CLAIM_TTL)) return@forEach

            dispatch(key) { play(game.id, round, ply) }
        }
    }

    /**
     * Plays ply [ply] of round [round], read again first: a board that moved
     * on since the scan — a resignation, an abort, a flag — is left alone.
     */
    private fun play(
        gameId: String,
        round: Int,
        ply: Int,
    ) {
        val game = gameRepository.findById(gameId).orElse(null) ?: return

        if (game.status !in MOVABLE || game.currentRoundNumber != round || game.moves.size + 1 != ply) return

        val bot = seatOnMove(game) ?: return
        val fen = game.fen ?: return
        val move = botEngine.chooseMove(fen, game.lobby.variant, BotLevel.of(bot))

        gameService.moveAs(
            bot,
            gameId,
            StompGameMoveDto(
                fromSquare = move.from,
                toSquare = move.to,
                uci = move.uci,
                time = now(),
                promotion = move.promotion,
                number = ply,
                roundNumber = round,
            ),
        )
    }

    /** Runs [work] on the bots' pool; a failure, or a full pool, lets [key] go for the next tick. */
    private fun dispatch(
        key: String,
        work: () -> Unit,
    ) {
        val task =
            Runnable {
                runCatching(work).onFailure {
                    log.info("Bot action {} not taken: {}", key, it.message)
                    claims.release(key)
                }
            }

        try {
            executor.execute(task)
        } catch (e: RejectedExecutionException) {
            log.warn("Bot pool full; {} waits for the next tick", key)
            claims.release(key)
        }
    }

    /**
     * When the bot's turn falls due: its pause after the last ply, or after the
     * board opened for the first one.
     */
    private fun dueAt(
        game: Game,
        bot: User,
        ply: Int,
    ): Long {
        val since = game.lastMove?.time ?: game.createdAt?.time ?: 0L
        val clock = if (bot.nickname == game.whitePlayerNickname) game.whitePlayerTime else game.blackPlayerTime
        val seed = "${game.id}:${game.currentRoundNumber}:$ply".hashCode().toLong()

        return since + BotThinkTime.delayMs(game.lobby.timeLimit, clock, game.lobby.timeIncrement, ply, seed)
    }

    private fun seatOnMove(game: Game): User? {
        val seat =
            when (game.currentSide) {
                GameSide.WHITE -> game.lobby.whitePlayer
                GameSide.BLACK -> game.lobby.blackPlayer
                null -> null
            }

        return seat?.takeIf { it.isBot }
    }

    /** The bot an offer is made to: the seat that did not make it. */
    private fun answeringSeat(game: Game): User? =
        listOfNotNull(game.lobby.whitePlayer, game.lobby.blackPlayer).firstOrNull { it.isBot && it.nickname != game.offerNickname }

    private fun declineOf(game: Game): StompGameInteractionDto? {
        val interaction =
            when {
                game.rematchOffered == true -> GameInteraction.REMATCH
                game.status == GameStatus.OFFER_DRAW -> GameInteraction.DRAW
                game.status == GameStatus.OFFER_REVERT_MOVE -> GameInteraction.REVERT_MOVE
                else -> return null
            }

        return StompGameInteractionDto(
            action = GameAction.CANCEL,
            interaction = interaction,
            offerId = game.offerId,
            roundNumber = game.currentRoundNumber,
        )
    }

    companion object {
        private val log = LoggerFactory.getLogger(BotPlayer::class.java)

        /** The statuses a move may be played in — `GameService.persistMove`'s own. */
        val MOVABLE =
            listOf(
                GameStatus.START,
                GameStatus.PROGRESS,
                GameStatus.OFFER_DRAW,
                GameStatus.OFFER_REVERT_MOVE,
                GameStatus.REVERT_MOVE,
            )

        /** The live offers a bot answers; a rematch is found by its own flag. */
        val OFFERS = listOf(GameStatus.OFFER_DRAW, GameStatus.OFFER_REVERT_MOVE)

        private const val MOVE_CLAIM = "bot_move"
        private const val ANSWER_CLAIM = "bot_answer"

        /** Outlasts the engine's search and the move's commit; a dead holder's claim lapses in it. */
        private val CLAIM_TTL: Duration = Duration.ofSeconds(30)
    }
}
