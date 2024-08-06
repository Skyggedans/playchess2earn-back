package com.playchess2earn.chess.service.impl

import com.antkorwin.xsync.XSync
import com.playchess2earn.chess.dto.LobbyGameDto
import com.playchess2earn.chess.dto.stomp.StompGameDto
import com.playchess2earn.chess.dto.stomp.StompGameInteractionDto
import com.playchess2earn.chess.dto.stomp.StompGameMoveDto
import com.playchess2earn.chess.dto.stomp.StompGameShortDto
import com.playchess2earn.chess.entity.*
import com.playchess2earn.chess.enums.*
import com.playchess2earn.chess.exception.ApiException
import com.playchess2earn.chess.exception.GameException
import com.playchess2earn.chess.mapper.GameMapper
import com.playchess2earn.chess.mapper.LobbyMapper
import com.playchess2earn.chess.mapper.lichess.LichessMapper
import com.playchess2earn.chess.repository.GameRepository
import com.playchess2earn.chess.service.*
import com.playchess2earn.scalachesswrapper.LichessGame
import org.springframework.cache.CacheManager
import org.springframework.cache.annotation.CachePut
import org.springframework.cache.annotation.Cacheable
import org.springframework.context.annotation.Lazy
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.http.HttpStatus
import org.springframework.messaging.simp.SimpMessagingTemplate
import org.springframework.security.core.Authentication
import org.springframework.stereotype.Service
import java.time.Duration
import java.util.concurrent.TimeUnit
import kotlin.math.max

@Service
class GameServiceImpl(
    private val cacheManager: CacheManager,
    private val gameMapper: GameMapper,
    private val gameRepository: GameRepository,
    private val lichessMapper: LichessMapper,
    private val lobbyMapper: LobbyMapper,
    private val moneyService: MoneyService,
    private val redisTemplate: RedisTemplate<String, Any>,
    private val socket: SimpMessagingTemplate,
    private val userService: UserService,
    private val xSync: XSync<Long>,
    @Lazy private val lobbyService: LobbyService,
    @Lazy private val self: GameService
) : GameService {
    data class LichessCacheEntry(
        val variant: String,
        val sans: List<String>
    )

    override fun checkGameTimers(gameId: String) {
        getGameTimersFromCache(gameId)?.let { timers ->
            val currentTime = System.currentTimeMillis()
            val expired = timers.expiration <= currentTime

            if (expired) {
                val winner = timers.side.negate()

                val game = loadGame(gameId).copy(
                    currentSide = null,
                    winnerSide = winner,
                    status = GameStatus.TIMEOUT
                ).let {
                    if (timers.side == GameSide.WHITE) {
                        it.copy(
                            whitePlayerTime = 0
                        )
                    } else {
                        it.copy(
                            blackPlayerTime = 0
                        )
                    }
                }.let {
                    incrementScoreForWinner(it, winner)
                }

                clearGameCaches(game.id)

                val gameDto = self.saveGame(game)

                sendGameState(gameMapper.mapToStompShortDto(gameDto))
                updateRunningGamesCachesAndSend(game)
            }
        }
    }

    override fun createGame(lobby: LobbyGame) {
        val whitePlayerUser = lobby.whitePlayer
        val blackPlayerUser = lobby.blackPlayer

        if (whitePlayerUser == null || blackPlayerUser == null) {
            throw ApiException(HttpStatus.NOT_FOUND, "User not found")
        }

        val variant = lichessMapper.mapToLichessVariant(lobby.variant)
        val lichessGame = LichessGame.create(variant)

        val game = Game(
            whitePlayerNickname = whitePlayerUser.nickname,
            blackPlayerNickname = blackPlayerUser.nickname,
            whitePlayerTime = lobby.time,
            blackPlayerTime = lobby.time,
            timeLimit = lobby.timeLimit,
            status = GameStatus.START,
            lobby = lobby,
            currentSide = GameSide.WHITE,
            moves = emptyList(),
            fen = lichessGame.fen,
            halfMoves = lichessGame.ply,
            fullMoves = lichessGame.fullMoveNumber
        )

        val gameDto = self.saveGame(game)

        updateLichessGamesCache(game, lichessGame)
        sendGameState(gameDto)
        updateRunningGamesCachesAndSend(game)
    }

    @Cacheable(value = [CACHE_GAMES], key = "#gameId")
    override fun getGame(gameId: String): StompGameDto = loadGame(gameId).let {
        gameMapper.mapToStompDto(it)
    }

    @CachePut(value = [CACHE_GAME_TIMERS], key = "#gameId")
    override fun getGameTimers(gameId: String, side: GameSide, expiration: Long): GameTimers =
        GameTimers(side, expiration)

    @Cacheable(value = [CACHE_RUNNING_GAMES], key = "#userId")
    override fun getRunningGames(userId: Long): List<StompGameDto> = gameRepository
        .findAllByLobbyWhitePlayerIdOrLobbyBlackPlayerIdAndStatusInOrderByUpdatedAtDesc(
            userId, userId, listOf(
                GameStatus.START,
                GameStatus.PROGRESS,
                GameStatus.OFFER_DRAW,
                GameStatus.OFFER_REVERT_MOVE,
                GameStatus.REVERT_MOVE
            )
        )
        .map {
            gameMapper.mapToStompDto(it)
        }

    override fun processInteraction(
        authentication: Authentication,
        gameId: String,
        interaction: StompGameInteractionDto
    ) {
        val authenticatedUser = userService.getAuthenticatedUser(authentication)
        val game = loadGame(gameId)

        checkAccess(authenticatedUser, game)

        val updatedGame = when (interaction.interaction) {
            GameInteraction.DRAW -> draw(interaction, authenticatedUser, game)
            GameInteraction.GIVE_UP -> giveUp(authenticatedUser, game)
            GameInteraction.REVERT_MOVE -> revertMove(interaction, authenticatedUser, game)
            GameInteraction.CANCEL_GAME -> cancelGame(authenticatedUser, game)
            GameInteraction.REMATCH -> rematch(interaction, authenticatedUser, game)
        }

        val gameDto = self.saveGame(updatedGame)

        if (interaction.interaction == GameInteraction.REMATCH) {
            sendGameState(gameDto)
        } else {
            sendGameState(gameMapper.mapToStompShortDto(gameDto))
        }

        updateRunningGamesCachesAndSend(game)
    }

    override fun move(
        authentication: Authentication,
        gameId: String,
        gameMoveDto: StompGameMoveDto
    ) {
        val authenticatedUser = userService.getAuthenticatedUser(authentication)
        val game = loadGame(gameId)

        checkAccess(authenticatedUser, game)

        if (!game.status.isInProgress && game.status !in listOf(
                GameStatus.OFFER_DRAW,
                GameStatus.OFFER_REVERT_MOVE,
                GameStatus.REVERT_MOVE
            )
        ) {
            throw GameException(
                game.id,
                StompErrorCode.GAME_NOT_STARTED,
                "Game not in progress"
            )
        }

        val lichessGame = getLichessGame(gameId)
        val fromSquare = gameMoveDto.fromSquare
        val toSquare = gameMoveDto.toSquare
        val lichessFromSquare = LichessGame.getSquareFromKey(fromSquare).asInt
        val lichessToSquare = LichessGame.getSquareFromKey(toSquare).asInt

        val piece = lichessGame.getPieceAt(lichessFromSquare).orElseThrow {
            GameException(
                game.id,
                StompErrorCode.NO_PIECE_AT_SQUARE,
                "No piece at specified square"
            )
        }

        val currentMoveSide = lichessMapper.mapToGameSide(lichessGame.currentColor)
        val promotion = gameMoveDto.promotion

        if (promotion != null) {
            validateMove(
                game,
                lichessGame,
                lichessFromSquare,
                lichessToSquare,
                promotion.lowercaseChar()
            )

            lichessGame.move(lichessFromSquare, lichessToSquare, promotion.lowercaseChar())
        } else {
            validateMove(game, lichessGame, lichessFromSquare, lichessToSquare)
            lichessGame.move(lichessFromSquare, lichessToSquare)
        }

        val san = lichessGame.lastMoveSan.orElse(null)
        val uci = lichessGame.lastMoveUci.orElse(null)
        val nextMoveSide = currentMoveSide.negate()
        val sans = lichessGame.sans.joinToString(" ")
        val currentTime = System.currentTimeMillis()

        val updatedGame = updatePlayerTimes(game, currentMoveSide, currentTime)
            .let {
                val lastMove = GameMove(
                    game = it,
                    fromSquare = fromSquare,
                    toSquare = toSquare,
                    piece = piece,
                    side = currentMoveSide,
                    time = currentTime,
                    whitePlayerTime = it.whitePlayerTime,
                    blackPlayerTime = it.blackPlayerTime,
                    san = san,
                    uci = uci,
                    number = it.moves.size + 1
                )

                it.copy(
                    currentSide = nextMoveSide,
                    fen = lichessGame.fen,
                    sans = sans,
                    halfMoves = lichessGame.ply,
                    fullMoves = lichessGame.fullMoveNumber,
                    lastMove = lastMove,
                    moves = it.moves + listOf(lastMove)
                )
            }
            .let {
                if (it.status in listOf(
                        GameStatus.OFFER_DRAW,
                        GameStatus.OFFER_REVERT_MOVE,
                        GameStatus.REVERT_MOVE
                    )
                ) {
                    it.copy(
                        status = GameStatus.PROGRESS
                    )
                } else {
                    it
                }
            }
            .let {
                if (currentMoveSide == GameSide.BLACK && it.status == GameStatus.START) {
                    it.copy(
                        status = GameStatus.PROGRESS
                    )
                } else {
                    it
                }
            }
            .let {
                when {
                    lichessGame.isAutoDraw || lichessGame.isInsufficientMaterial ->
                        declareDraw(it)

                    lichessGame.isCheckMate -> declareCheckmate(it, currentMoveSide)
                    else -> it
                }
            }

        if (updatedGame.lobby.timeLimit == GameTimeLimit.LIMITED &&
            updatedGame.status == GameStatus.PROGRESS
        ) {
            updateGameTimersCache(updatedGame, nextMoveSide)
        }

        updateLichessGamesCache(updatedGame, lichessGame)

        val gameDto = self.saveGame(updatedGame)

        sendGameState(gameMapper.mapToStompShortDto(gameDto))
        updateRunningGamesCachesAndSend(updatedGame)
    }

    override fun rematch(interaction: StompGameInteractionDto, user: User, game: Game): Game =
        processRematchOffer(interaction, user, game).let { processedGame ->
            if (interaction.action == GameAction.CONFIRM) {
                val lichessVariant =
                    lichessMapper.mapToLichessVariant(processedGame.lobby.variant)
                val lichessGame = LichessGame.create(lichessVariant)

                updateLichessGamesCache(processedGame, lichessGame)

                processedGame.copy(
                    blackPlayerTime = processedGame.lobby.time,
                    currentSide = GameSide.WHITE,
                    fen = lichessGame.fen,
                    halfMoves = lichessGame.ply,
                    fullMoves = lichessGame.fullMoveNumber,
                    lastMove = null,
                    moves = mutableListOf(),
                    offerNickname = null,
                    rematchOffered = null,
                    status = GameStatus.START,
                    timesPlayed = processedGame.timesPlayed + 1,
                    whitePlayerTime = processedGame.lobby.time,
                    winnerSide = null
                )
            } else {
                processedGame
            }
        }

    @CachePut(value = [CACHE_GAMES], key = "#game.id")
    override fun saveGame(game: Game): StompGameDto = gameRepository.save(game).let {
        gameMapper.mapToStompDto(it)
    }

    override fun sendGameState(gameDto: StompGameShortDto) {
        socket.convertAndSend(String.format(TOPIC_GAME_ID, gameDto.id), gameDto)
    }

    override fun sendGameState(gameDto: StompGameDto) {
        socket.convertAndSend(String.format(TOPIC_GAME_ID, gameDto.id), gameDto)
    }

    override fun sendGameState(gameId: String) {
        try {
            val gameDto = getGame(gameId)

            socket.convertAndSend(String.format(TOPIC_GAME_ID, gameId), gameDto)
        } catch (e: GameException) {
            try {
                val lobbyGameDto = lobbyService.getGame(gameId)

                getEphemeralGameState(lobbyGameDto).let {
                    socket.convertAndSend(String.format(TOPIC_GAME_ID, it.id), it)
                }
            } catch (_: ApiException) {
                throw e
            }
        }
    }

    override fun sendRunningGames(userId: Long) {
        self.getRunningGames(userId).also {
            socket.convertAndSend(String.format(TOPIC_RUNNING, userId), it)
        }
    }

    override fun sendRunningGames(userId: Long, runningGames: List<StompGameDto>) {
        socket.convertAndSend(String.format(TOPIC_RUNNING, userId), runningGames)
    }

    @CachePut(value = [CACHE_RUNNING_GAMES], key = "#userId")
    override fun updateUsersRunningGamesCache(userId: Long, game: Game): List<StompGameDto> =
        xSync.evaluate(userId) {
            getRunningGames(userId)
                .filterNot {
                    it.id == game.id
                }
                .let {
                    if (game.status.isInProgress || game.status == GameStatus.OFFER_REMATCH) {
                        listOf(gameMapper.mapToStompDto(game)) + it
                    } else {
                        it
                    }
                }
        }

    private fun cancelGame(user: User, game: Game): Game {
        if (game.status !in listOf(GameStatus.START, GameStatus.REVERT_MOVE)) {
            throw GameException(
                game.id,
                StompErrorCode.UNABLE_TO_CANCEL_GAME,
                "Cannot cancel a game in progress"
            )
        }

        moneyService.takeCommission(user)
        clearGameCaches(game.id)

        return game.copy(
            status = GameStatus.CANCEL
        )
    }

    private fun checkAccess(user: User, game: Game) {
        if (game.whitePlayerNickname != user.nickname && game.blackPlayerNickname != user.nickname) {
            throw GameException(
                game.id,
                StompErrorCode.USER_NOT_IN_GAME,
                "User is not in the game"
            )
        }
    }

    private fun clearGameCaches(gameId: String) {
        evictLichessGameFromCache(gameId)
        evictGameTimersFromCache(gameId)
    }

    private fun declareCheckmate(game: Game, side: GameSide): Game = game
        .copy(
            status = GameStatus.FINISH,
            currentSide = null,
            winnerSide = side
        )
        .also {
            incrementScoreForWinner(it, side)
            clearGameCaches(it.id)
        }

    private fun declareDraw(game: Game): Game = game
        .copy(
            status = GameStatus.DRAW,
            currentSide = null,
            winnerSide = null
        )
        .also {
            clearGameCaches(it.id)
        }

    private fun draw(interaction: StompGameInteractionDto, user: User, game: Game): Game =
        processOffer(interaction, user, game, GameStatus.OFFER_DRAW).let {
            if (interaction.action == GameAction.CONFIRM) {
                declareDraw(it)
            } else {
                it
            }
        }

    private fun evictLichessGameFromCache(gameId: String) {
        cacheManager.getCache(CACHE_LICHESS_GAMES)!!.evict(gameId)
    }

    private fun evictGameTimersFromCache(gameId: String) {
        cacheManager.getCache(CACHE_GAME_TIMERS)!!.evict(gameId)
    }

    private fun getEphemeralGameState(lobbyGameDto: LobbyGameDto): StompGameDto = StompGameDto(
        blackPlayerScore = 0,
        blackPlayerTime = lobbyGameDto.time,
        fullMoves = 0,
        halfMoves = 0,
        id = lobbyGameDto.id,
        lobby = lobbyMapper.mapToStompDto(lobbyGameDto),
        moves = emptyList(),
        rematchOffered = false,
        status = GameStatus.WAITING_FOR_OPPONENT,
        timesPlayed = 0,
        whitePlayerScore = 0,
        whitePlayerTime = lobbyGameDto.time
    )

    private fun getLichessGame(gameId: String): LichessGame =
        cacheManager
            .getCache(CACHE_LICHESS_GAMES)!!
            .get(gameId, LichessCacheEntry::class.java)
            ?.let { LichessGame.create(it.variant, it.sans) }
            ?: getDefaultLichessGame(gameId)

    private fun getDefaultLichessGame(gameId: String): LichessGame = loadGame(gameId).let {
        val variant = lichessMapper.mapToLichessVariant(it.lobby.variant)
        val sans = it.sans?.split(" ".toRegex()) ?: emptyList()

        LichessGame.create(variant, sans)
    }

    private fun getGameTimersFromCache(gameId: String): GameTimers? =
        cacheManager.getCache(CACHE_GAME_TIMERS)!!.get(gameId, GameTimers::class.java)

    private fun getSideByNickname(game: Game, user: User): GameSide =
        if (game.whitePlayerNickname == user.nickname) GameSide.WHITE else GameSide.BLACK

    private fun giveUp(user: User, game: Game): Game {
        if (game.status != GameStatus.PROGRESS) {
            throw GameException(
                game.id,
                StompErrorCode.GAME_NOT_STARTED,
                "Game not in progress"
            )
        }

        val side = getSideByNickname(game, user)
        val winner = side.negate()

        return game
            .copy(
                status = GameStatus.GIVE_UP,
                winnerSide = winner
            )
            .also {
                incrementScoreForWinner(it, winner)
                clearGameCaches(it.id)
            }
    }

    private fun incrementScoreForWinner(game: Game, winnerSide: GameSide): Game =
        if (winnerSide == GameSide.WHITE) {
            game.copy(
                whitePlayerScore = game.whitePlayerScore + 1
            )
        } else {
            game.copy(
                blackPlayerScore = game.blackPlayerScore + 1
            )
        }

    private fun loadGame(gameId: String): Game = gameRepository
        .findById(gameId)
        .orElseThrow {
            GameException(
                gameId,
                StompErrorCode.GAME_NOT_FOUND,
                "Game not found"
            )
        }

    private fun processOffer(
        interaction: StompGameInteractionDto, user: User, game: Game, gameStatus: GameStatus,
    ): Game = when (interaction.action) {
        GameAction.OFFER -> {
            if (!game.status.isInProgress) {
                throw GameException(
                    game.id,
                    StompErrorCode.GAME_NOT_STARTED,
                    "Game not in progress"
                )
            }

            if (game.offerNickname != null) {
                throw GameException(
                    game.id,
                    StompErrorCode.OFFER_ALREADY_SENT,
                    "Offer has been sent"
                )
            }

            game.copy(
                offerNickname = user.nickname,
                status = GameStatus.getStatus(interaction.action, interaction.interaction)
            )
        }

        GameAction.CONFIRM -> {
            if (game.status != gameStatus) {
                throw GameException(
                    game.id,
                    StompErrorCode.UNABLE_TO_CONFIRM_OFFER,
                    "Unable to confirm the offer"
                )
            }

            if (game.offerNickname == user.nickname) {
                throw GameException(
                    game.id,
                    StompErrorCode.OFFER_SENT_TO_SELF,
                    "Offer has been sent to self"
                )
            }

            game.copy(
                offerNickname = null,
                rematchOffered = null,
                status = GameStatus.PROGRESS
            )
        }

        GameAction.CANCEL -> {
            if (game.offerNickname == null) {
                throw GameException(
                    game.id,
                    StompErrorCode.UNABLE_TO_CANCEL_GAME,
                    "Game can't be canceled"
                )
            }

            game.copy(
                offerNickname = null,
                rematchOffered = null,
                status = if (game.rematchOffered == true) GameStatus.FINISH else GameStatus.PROGRESS
            )
        }
    }

    private fun processRematchOffer(
        interaction: StompGameInteractionDto,
        user: User,
        game: Game,
    ): Game = when (interaction.action) {
        GameAction.OFFER -> {
            if (game.offerNickname != null) {
                throw GameException(
                    game.id,
                    StompErrorCode.OFFER_ALREADY_SENT,
                    "Offer has been sent"
                )
            }

            game.copy(
                offerNickname = user.nickname,
                rematchOffered = true
            )
        }

        GameAction.CONFIRM -> {
            if (game.rematchOffered == false) {
                throw GameException(
                    game.id,
                    StompErrorCode.UNABLE_TO_CONFIRM_OFFER,
                    "Unable to confirm the offer"
                )
            }

            if (game.offerNickname == user.nickname) {
                throw GameException(
                    game.id,
                    StompErrorCode.OFFER_SENT_TO_SELF,
                    "Offer has been sent to self"
                )
            }

            game.copy(
                offerNickname = null,
                rematchOffered = false
            )
        }

        GameAction.CANCEL -> {
            if (game.offerNickname == null) {
                throw GameException(
                    game.id,
                    StompErrorCode.UNABLE_TO_CANCEL_GAME,
                    "Game can't be canceled"
                )
            }

            game.copy(
                offerNickname = null,
                rematchOffered = false
            )
        }
    }

    private fun revertMove(interaction: StompGameInteractionDto, user: User, game: Game): Game =
        processOffer(interaction, user, game, GameStatus.OFFER_REVERT_MOVE).let { processedGame ->
            if (interaction.action == GameAction.CONFIRM) {
                val moves = processedGame.moves

                if (moves.isEmpty()) {
                    throw GameException(
                        processedGame.id,
                        StompErrorCode.UNABLE_TO_REVERT_MOVE,
                        "Unable to revert move"
                    )
                }

                val lichessGame = getLichessGame(processedGame.id)

                lichessGame.undoMove()
                updateLichessGamesCache(processedGame, lichessGame)

                val movesNoLast = moves.dropLast(1)
                val gameMove = movesNoLast.last()
                val currentSide = lichessMapper.mapToGameSide(lichessGame.currentColor)

                processedGame
                    .copy(
                        blackPlayerTime = gameMove.blackPlayerTime,
                        currentSide = currentSide,
                        fen = lichessGame.fen,
                        halfMoves = lichessGame.ply,
                        fullMoves = lichessGame.fullMoveNumber,
                        lastMove = gameMove,
                        moves = movesNoLast,
                        status = GameStatus.REVERT_MOVE,
                        whitePlayerTime = gameMove.whitePlayerTime
                    )
                    .also {
                        if (it.timeLimit == GameTimeLimit.LIMITED && movesNoLast.size >= 2) {
                            updateGameTimersCache(it, currentSide)
                        } else {
                            evictGameTimersFromCache(it.id)
                        }
                    }
            } else {
                processedGame
            }
        }

    private fun updateLichessGamesCache(game: Game, lichessGame: LichessGame) {
        val entry = LichessCacheEntry(
            variant = lichessMapper.mapToLichessVariant(game.lobby.variant), sans = lichessGame.sans
        )

        cacheManager.getCache(CACHE_LICHESS_GAMES)!!.put(game.id, entry)

        val ttl = if (game.timeLimit == GameTimeLimit.LIMITED) {
            (max(
                game.whitePlayerTime.toDouble(),
                game.blackPlayerTime.toDouble()
            ) / 1000 + Duration.ofSeconds(300).toSeconds()).toLong()
        } else {
            Duration.ofDays(1).toSeconds()
        }

        redisTemplate.expire(CACHE_LICHESS_GAMES + "::" + game.id, ttl, TimeUnit.SECONDS)
    }

    private fun updateRunningGamesCachesAndSend(game: Game) {
        val whitePlayerId = game.lobby.whitePlayer!!.id!!
        val blackPlayerId = game.lobby.blackPlayer!!.id!!
        val whitePlayerRunningGames = self.updateUsersRunningGamesCache(whitePlayerId, game)
        val blackPlayerRunningGames = self.updateUsersRunningGamesCache(blackPlayerId, game)

        sendRunningGames(whitePlayerId, whitePlayerRunningGames)
        sendRunningGames(blackPlayerId, blackPlayerRunningGames)
    }

    private fun updateGameTimersCache(game: Game, side: GameSide) {
        val currentTime = System.currentTimeMillis()
        val timeLeft = if (side == GameSide.WHITE) game.whitePlayerTime else game.blackPlayerTime
        val timeExpiration = currentTime + timeLeft

        self.getGameTimers(game.id, side, timeExpiration)

        redisTemplate.expire(
            CACHE_GAME_TIMERS + "::" + game.id,
            Duration.ofMillis(timeLeft.toLong()).plus(Duration.ofSeconds(15)).toSeconds(),
            TimeUnit.SECONDS
        )
    }

    private fun updatePlayerTimes(game: Game, side: GameSide, currentTime: Long): Game =
        if (game.lobby.timeLimit == GameTimeLimit.LIMITED && game.status.isInProgress && game.moves.size >= 2) {
            val timeSpentOnMove = currentTime - game.lastMove!!.time

            if (side == GameSide.WHITE) {
                val timeLeft = game.whitePlayerTime - timeSpentOnMove + game.lobby.timeIncrement

                game.copy(
                    whitePlayerTime = timeLeft.toInt()
                )
            } else {
                val timeLeft = game.blackPlayerTime - timeSpentOnMove + game.lobby.timeIncrement

                game.copy(
                    blackPlayerTime = timeLeft.toInt()
                )
            }
        } else {
            game
        }

    private fun validateMove(game: Game, lichessGame: LichessGame, from: Int, to: Int) {
        val hasValidMove = lichessGame.isMoveLegal(from, to)

        if (!hasValidMove) {
            throw GameException(
                game.id,
                StompErrorCode.MOVE_NOT_VALID,
                "Move is illegal"
            )
        }
    }

    private fun validateMove(
        game: Game,
        lichessGame: LichessGame,
        from: Int,
        to: Int,
        promotion: Char
    ) {
        val hasValidMove = lichessGame.isMoveLegal(from, to, promotion)

        if (!hasValidMove) {
            throw GameException(
                game.id,
                StompErrorCode.MOVE_NOT_VALID,
                "Move is illegal"
            )
        }
    }

    companion object {
        private const val CACHE_GAME_TIMERS = "timers_cache"
        private const val CACHE_GAMES = "games_cache"
        private const val CACHE_LICHESS_GAMES = "lichess_cache"
        private const val CACHE_RUNNING_GAMES = "running_games_cache"
        private const val TOPIC_GAME_ID = "/topic/game/%s"
        private const val TOPIC_RUNNING = "/topic/running/%s"
    }
}

