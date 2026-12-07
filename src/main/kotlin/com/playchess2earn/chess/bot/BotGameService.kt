package com.playchess2earn.chess.bot

import com.playchess2earn.chess.bot.dto.BotGameCreatedDto
import com.playchess2earn.chess.bot.dto.BotGameRequestDto
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.game.GameStatus
import com.playchess2earn.chess.lobby.LobbyService
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.exception.CodedApiException
import com.playchess2earn.chess.user.AccountLockProvider
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.isBot
import com.playchess2earn.chess.user.isService
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import java.time.Duration
import java.util.Date
import kotlin.random.Random

/**
 * Opens a game against a bot (EG-882) — what a player is offered when the
 * matchmaking pool found nobody.
 *
 * Free and unrated, against the account of the level asked for, on the side
 * asked for (RANDOM drawn here). One bot game at a time: while the last one is
 * on, the answer is 409 [ApiErrorCode.BOT_GAME_ACTIVE] naming it, so the
 * client can take the player back to it. A claim per player keeps a double
 * click from opening two. The bots play classic and antichess only.
 */
@Service
class BotGameService(
    private val lobbyService: LobbyService,
    private val botAccounts: BotAccounts,
    private val gameRepository: GameRepository,
    private val accountLockProvider: AccountLockProvider,
    private val claims: BotClaims,
    private val random: Random,
) {
    @Autowired
    constructor(
        lobbyService: LobbyService,
        botAccounts: BotAccounts,
        gameRepository: GameRepository,
        accountLockProvider: AccountLockProvider,
        claims: BotClaims,
    ) : this(lobbyService, botAccounts, gameRepository, accountLockProvider, claims, Random.Default)

    fun start(
        user: User,
        request: BotGameRequestDto,
    ): BotGameCreatedDto {
        if (user.isBot || user.isService) throw ApiException(HttpStatus.FORBIDDEN, "This account does not play the bots")

        val userId = user.id ?: throw ApiException(HttpStatus.UNAUTHORIZED, "Sign in to play")

        if (accountLockProvider.lockFor(userId) != null) throw ApiException(HttpStatus.LOCKED, "Your account is locked")

        if (request.variant !in PLAYED) {
            throw CodedApiException(
                HttpStatus.BAD_REQUEST,
                ApiErrorCode.BOT_VARIANT_UNSUPPORTED,
                "The bots play classic and antichess only",
            )
        }

        if (request.timeLimit == GameTimeLimit.LIMITED && request.time <= 0) {
            throw ApiException(HttpStatus.BAD_REQUEST, "A timed game needs time on the clock")
        }

        activeGame(userId)?.let { throw stillOn(it) }

        val claim = "$START_CLAIM::$userId"

        // The other half of a double click is opening this player's game.
        if (!claims.claim(claim, START_CLAIM_TTL)) throw stillOn(null)

        try {
            // Asked again under the claim: the answer above is from before it.
            activeGame(userId)?.let { throw stillOn(it) }

            val bot = botAccounts.account(request.level)
            val playerIsWhite =
                when (request.side) {
                    GameSideSelection.WHITE -> true
                    GameSideSelection.BLACK -> false
                    GameSideSelection.RANDOM -> random.nextBoolean()
                }
            val lobby =
                lobbyService.createBotPairing(
                    white = if (playerIsWhite) user else bot,
                    black = if (playerIsWhite) bot else user,
                    creator = user,
                    variant = request.variant,
                    timeLimit = request.timeLimit,
                    timeMs = request.time,
                    timeIncrementMs = request.timeIncrement,
                )

            return BotGameCreatedDto(lobby.id)
        } finally {
            claims.release(claim)
        }
    }

    private fun activeGame(userId: Long): String? =
        gameRepository.findActiveBotGameId(
            userId = userId,
            inProgress = IN_PROGRESS,
            openedSince = Date(System.currentTimeMillis() - OPENING_WINDOW.toMillis()),
        )

    private fun stillOn(gameId: String?) =
        CodedApiException(HttpStatus.CONFLICT, ApiErrorCode.BOT_GAME_ACTIVE, "Your bot game is still on", gameId)

    companion object {
        /** The variants the bots play. */
        val PLAYED = setOf(GameVariant.CLASSIC, GameVariant.ANTICHESS)

        val IN_PROGRESS = GameStatus.entries.filter { it.isInProgress }.map { it.name }

        /** How long an accepted bot game whose game is not there yet still counts as on. */
        val OPENING_WINDOW: Duration = Duration.ofMinutes(2)

        private const val START_CLAIM = "bot_game_start"
        private val START_CLAIM_TTL: Duration = Duration.ofSeconds(10)
    }
}
