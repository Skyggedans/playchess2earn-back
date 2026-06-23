package com.playchess2earn.chess.game

import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.annotation.JsonTypeName
import com.playchess2earn.chess.game.dto.StompGameDto
import com.playchess2earn.chess.game.dto.StompGameInteractionDto
import com.playchess2earn.chess.game.dto.StompGameMoveDto
import com.playchess2earn.chess.game.dto.GameHistoryDto
import com.playchess2earn.chess.game.dto.StompGameShortDto
import com.playchess2earn.chess.game.dto.GameRoundDto
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.lobby.LobbyMapper
import com.playchess2earn.chess.lobby.LobbyRepository
import com.playchess2earn.chess.lobby.LobbyService
import com.playchess2earn.chess.lobby.dto.LobbyGameDto
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.event.CreateLiveKitRoomEvent
import com.playchess2earn.chess.shared.event.DeleteLiveKitRoomEvent
import com.playchess2earn.chess.shared.event.EvaluatePositionEvent
import com.playchess2earn.chess.shared.event.StartRecordingEvent
import com.playchess2earn.chess.shared.event.StopRecordingEvent
import com.playchess2earn.chess.shared.event.LobbyGameReadyToStartEvent
import com.playchess2earn.chess.shared.event.NotificationInviteAcceptedEvent
import com.playchess2earn.chess.shared.event.StompSendEvent
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.web.StompErrorCode
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserService
import com.playchess2earn.scalachesswrapper.LichessGame
import jakarta.persistence.EntityManager
import jakarta.persistence.PersistenceContext
import org.springframework.cache.CacheManager
import org.springframework.cache.annotation.CachePut
import org.springframework.cache.annotation.Cacheable
import org.springframework.context.ApplicationEventPublisher
import org.springframework.context.annotation.Lazy
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.http.HttpStatus
import org.springframework.modulith.events.ApplicationModuleListener
import org.springframework.security.core.Authentication
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlin.math.max


@JsonTypeName("GameTimers")
data class GameTimers(
    @param:JsonProperty("side")
    val side: GameSide,

    @param:JsonProperty("expiration")
    val expiration: Long,
)

@Service
class GameService(
    private val cacheManager: CacheManager,
    @PersistenceContext private val entityManager: EntityManager,
    private val gameMapper: GameMapper,
    private val gameMoveMapper: GameMoveMapper,
    private val gameRepository: GameRepository,
    private val gameRoundRepository: GameRoundRepository,
    private val lichessMapper: LichessMapper,
    private val eventPublisher: ApplicationEventPublisher,
    private val lobbyMapper: LobbyMapper,
    private val moneyService: MoneyService,
    private val redisTemplate: RedisTemplate<String, Any>,
    private val runningGamesService: RunningGamesService,
    private val userService: UserService,
    @param:Lazy private val lobbyService: LobbyService,
    @param:Lazy private val self: GameService,
    private val lobbyRepository: LobbyRepository,
)  {
    @JsonTypeName("LichessCacheEntry")
    data class LichessCacheEntry(
        val variant: String,
        val sans: List<String>
    )

    @ApplicationModuleListener
    fun onNotificationInviteAccepted(event: NotificationInviteAcceptedEvent) {
        createGameForLobby(event.lobbyGameId)
    }

    @ApplicationModuleListener
    fun onLobbyGameReadyToStart(event: LobbyGameReadyToStartEvent) {
        createGameForLobby(event.lobbyGameId)
    }

    private fun createGameForLobby(lobbyGameId: String) {
        val lobby = lobbyRepository.findById(lobbyGameId).orElseThrow {
            ApiException(HttpStatus.NOT_FOUND, "Lobby game $lobbyGameId not found")
        }
        createGame(lobby)
    }


    @Transactional
    fun checkGameTimers(gameId: String) {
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
                }.let {
                    settleRating(it)
                }

                cleanUp(game)

                val gameDto = self.saveGame(game)

                publishGameState(gameMapper.mapToStompShortDto(gameDto))
                runningGamesService.updateCachesAndSend(game)
            }
        }
    }

    fun createGame(lobby: LobbyGame) {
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
            allMoves = emptyList(),
            fen = lichessGame.fen,
            halfMoves = lichessGame.ply,
            fullMoves = lichessGame.fullMoveNumber
        )

        val gameDto = self.saveGame(game)

        updateLichessGamesCache(game, lichessGame)
        publishGameState(gameDto)
        publishEvaluationEvent(game, null)

        runningGamesService.updateCachesAndSend(game)

        if (game.lobby.recordable) {
            eventPublisher.publishEvent(CreateLiveKitRoomEvent(game.id))
            eventPublisher.publishEvent(StartRecordingEvent(game.id, game.currentRoundNumber))
        }
    }

    @Cacheable(value = [CACHE_GAMES], key = "#gameId")
    fun getGame(gameId: String): StompGameDto = loadGame(gameId).let {
        gameMapper.mapToStompDto(it)
    }

    fun getRounds(gameId: String): List<GameRoundDto> {
        val game = loadGame(gameId)
        return gameRoundRepository.findAllByGameIdOrderByNumberAsc(gameId).map { mapRound(game, it) }
    }

    fun getRound(gameId: String, roundNumber: Int): GameRoundDto {
        val game = loadGame(gameId)
        val round = gameRoundRepository.findByGameIdAndNumber(gameId, roundNumber)
            ?: throw ApiException(HttpStatus.NOT_FOUND, "Round $roundNumber for game $gameId not found")

        return mapRound(game, round)
    }

    /** Finished games for [userId], expressed relative to that user. */
    fun getUserHistory(userId: Long): List<GameHistoryDto> {
        val statuses = listOf(
            GameStatus.FINISH,
            GameStatus.TIMEOUT,
            GameStatus.DRAW,
            GameStatus.RESIGN,
        )

        return gameRepository.findUserHistory(userId, statuses).map { game ->
            val lobby = game.lobby
            val isWhite = lobby.whitePlayer?.id == userId
            val opponent = if (isWhite) lobby.blackPlayer else lobby.whitePlayer
            val mySide = if (isWhite) GameSide.WHITE else GameSide.BLACK
            val result = when {
                game.winnerSide == null -> GameHistoryResult.DRAW
                game.winnerSide == mySide -> GameHistoryResult.WIN
                else -> GameHistoryResult.LOSS
            }

            val stake = lobby.bet
            val money = when (result) {
                GameHistoryResult.WIN -> stake
                GameHistoryResult.LOSS -> stake.negate()
                GameHistoryResult.DRAW -> BigDecimal.ZERO
            }

            GameHistoryDto(
                id = game.id,
                variant = lobby.variant,
                timeBase = lobby.time,
                timeIncrement = lobby.timeIncrement,
                opponentNickname = opponent?.nickname,
                opponentRating = opponent?.rating,
                white = isWhite,
                result = result,
                ratingDelta = if (isWhite) {
                    game.whiteRatingDelta ?: 0
                } else {
                    game.blackRatingDelta ?: 0
                },
                stake = stake,
                money = money,
                playedAt = (game.updatedAt ?: game.createdAt)?.time ?: 0L,
            )
        }
    }

    @CachePut(value = [CACHE_GAME_TIMERS], key = "#gameId")
    fun getGameTimers(gameId: String, side: GameSide, expiration: Long): GameTimers =
        GameTimers(side, expiration)

    @Transactional
    fun processInteraction(
        authentication: Authentication,
        gameId: String,
        interaction: StompGameInteractionDto
    ) {
        val authenticatedUser = userService.getAuthenticatedUser(authentication)
        val game = loadGame(gameId)

        checkAccess(authenticatedUser, game)

        val updatedGame = when (interaction.interaction) {
            GameInteraction.DRAW -> draw(interaction, authenticatedUser, game)
            GameInteraction.RESIGN -> resign(authenticatedUser, game)
            GameInteraction.REVERT_MOVE -> revertMove(interaction, authenticatedUser, game)
            GameInteraction.CANCEL_GAME -> cancelGame(authenticatedUser, game)
            GameInteraction.REMATCH -> rematch(interaction, authenticatedUser, game)
        }

        val gameDto = self.saveGame(updatedGame)

        if (interaction.interaction == GameInteraction.REMATCH &&
            interaction.action == GameAction.CONFIRM &&
            updatedGame.lobby.recordable
        ) {
            eventPublisher.publishEvent(CreateLiveKitRoomEvent(updatedGame.id))
            eventPublisher.publishEvent(StartRecordingEvent(updatedGame.id, updatedGame.currentRoundNumber))
        }

        if (interaction.interaction == GameInteraction.REMATCH &&
            interaction.action == GameAction.CONFIRM
        ) {
            publishEvaluationEvent(updatedGame, null)
        }

        if (interaction.interaction == GameInteraction.REMATCH) {
            publishGameState(gameDto)
        } else {
            publishGameState(gameMapper.mapToStompShortDto(gameDto))
        }

        runningGamesService.updateCachesAndSend(game)
    }

    @Transactional
    fun move(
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
                StompErrorCode.GAME_NOT_STARTED,
                "Game not in progress",
                game.id
            )
        }

        val lichessGame = getLichessGame(gameId)
        val fromSquare = gameMoveDto.fromSquare
        val toSquare = gameMoveDto.toSquare
        val lichessFromSquare = LichessGame.getSquareFromKey(fromSquare).asInt
        val lichessToSquare = LichessGame.getSquareFromKey(toSquare).asInt
        val piece = lichessGame.getPieceAt(lichessFromSquare).orElseThrow {
            GameException(
                StompErrorCode.NO_PIECE_AT_SQUARE,
                "No piece at specified square",
                game.id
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
                    roundNumber = it.currentRoundNumber,
                    number = it.moves.size + 1,
                    videoOffsetMs = computeVideoOffsetMs(it, currentTime),
                )

                it.copy(
                    currentSide = nextMoveSide,
                    fen = lichessGame.fen,
                    sans = sans,
                    halfMoves = lichessGame.ply,
                    fullMoves = lichessGame.fullMoveNumber,
                    allMoves = it.allMoves + listOf(lastMove)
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

        publishGameState(gameMapper.mapToStompShortDto(gameDto))
        publishEvaluationEvent(updatedGame, updatedGame.lastMove?.number)
        runningGamesService.updateCachesAndSend(updatedGame)
    }

    fun rematch(interaction: StompGameInteractionDto, user: User, game: Game): Game =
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
                    sans = null,
                    evaluationCp = null,
                    evaluationMate = null,
                    evaluationDepth = null,
                    evaluationBestMove = null,
                    evaluationEngine = null,
                    offerNickname = null,
                    rematchOffered = null,
                    status = GameStatus.START,
                    currentRoundNumber = processedGame.currentRoundNumber + 1,
                    whitePlayerTime = processedGame.lobby.time,
                    winnerSide = null
                )
            } else {
                processedGame
            }
        }

    @CachePut(value = [CACHE_GAMES], key = "#game.id")
    @Transactional
    fun saveGame(game: Game): StompGameDto {
        val saved = if (game.createdAt == null) {
            entityManager.persist(game)
            game
        } else {
            entityManager.merge(game)
        }

        entityManager.flush()
        syncCurrentRound(saved)

        return gameMapper.mapToStompDto(saved)
    }

    fun publishGameState(gameDto: StompGameShortDto) {
        eventPublisher.publishEvent(StompSendEvent(String.format(TOPIC_GAME_ID, gameDto.id), gameDto))
    }

    fun publishGameState(gameDto: StompGameDto) {
        eventPublisher.publishEvent(StompSendEvent(String.format(TOPIC_GAME_ID, gameDto.id), gameDto))
    }

    fun publishGameState(gameId: String) {
        try {
            val gameDto = self.getGame(gameId)

            eventPublisher.publishEvent(StompSendEvent(String.format(TOPIC_GAME_ID, gameId), gameDto))
        } catch (e: GameException) {
            try {
                val lobbyGameDto = lobbyService.getGame(gameId)

                getEphemeralGameState(lobbyGameDto).let {
                    eventPublisher.publishEvent(StompSendEvent(String.format(TOPIC_GAME_ID, it.id), it))
                }
            } catch (_: ApiException) {
                throw e
            }
        }
    }

    private fun cancelGame(user: User, game: Game): Game {
        if (game.status !in listOf(GameStatus.START, GameStatus.REVERT_MOVE)) {
            throw GameException(
                StompErrorCode.UNABLE_TO_CANCEL_GAME,
                "Cannot cancel a game in progress",
                game.id
            )
        }

        moneyService.takeCommission(user)
        cleanUp(game)

        return game.copy(
            status = GameStatus.CANCEL
        )
    }

    private fun checkAccess(user: User, game: Game) {
        if (game.whitePlayerNickname != user.nickname && game.blackPlayerNickname != user.nickname) {
            throw GameException(
                StompErrorCode.USER_NOT_IN_GAME,
                "User is not in the game",
                game.id
            )
        }
    }

    private fun cleanUp(game: Game) {
        // Stop first so the Egress finalizes the mp4 cleanly before the
        // room goes away. Both events run AFTER_COMMIT, in publish order.
        eventPublisher.publishEvent(StopRecordingEvent(game.id, game.currentRoundNumber))
        eventPublisher.publishEvent(DeleteLiveKitRoomEvent(game.id))

        evictLichessGameFromCache(game.id)
        evictGameTimersFromCache(game.id)
    }

    private fun declareCheckmate(game: Game, side: GameSide): Game = game
        .copy(
            status = GameStatus.FINISH,
            currentSide = null,
            winnerSide = side
        )
        .also {
            incrementScoreForWinner(it, side)
            cleanUp(it)
        }
        .let { settleRating(it) }

    private fun declareDraw(game: Game): Game = game
        .copy(
            status = GameStatus.DRAW,
            currentSide = null,
            winnerSide = null
        )
        .also {
            cleanUp(it)
        }
        .let { settleRating(it) }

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
        currentRoundNumber = 0,
        moves = emptyList(),
        rematchOffered = false,
        status = GameStatus.WAITING_FOR_OPPONENT,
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

    private fun resign(user: User, game: Game): Game {
        if (game.status != GameStatus.PROGRESS) {
            throw GameException(
                StompErrorCode.GAME_NOT_STARTED,
                "Game not in progress",
                game.id
            )
        }

        val side = getSideByNickname(game, user)
        val winner = side.negate()

        return game
            .copy(
                status = GameStatus.RESIGN,
                winnerSide = winner
            )
            .also {
                incrementScoreForWinner(it, winner)
                cleanUp(it)
            }
            .let { settleRating(it) }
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

    /**
     * Settles the ELO rating change for a finished rated round: updates both
     * players' ratings and accumulates the per-game deltas. Casual games
     * (no stake) and games missing a player are left untouched.
     */
    private fun settleRating(game: Game): Game {
        val lobby = game.lobby
        val white = lobby.whitePlayer
        val black = lobby.blackPlayer

        if (lobby.bet <= BigDecimal.ZERO || white?.id == null || black?.id == null) {
            return game
        }

        val scoreWhite = when (game.winnerSide) {
            GameSide.WHITE -> 1.0
            GameSide.BLACK -> 0.0
            null -> 0.5
        }

        val expectedWhite = 1.0 / (1.0 + Math.pow(10.0, (black.rating - white.rating) / 400.0))
        val deltaWhite = Math.round(ELO_K * (scoreWhite - expectedWhite)).toInt()
        val deltaBlack = -deltaWhite

        userService.applyRatingDelta(white, deltaWhite)
        userService.applyRatingDelta(black, deltaBlack)

        return game.copy(
            whiteRatingDelta = (game.whiteRatingDelta ?: 0) + deltaWhite,
            blackRatingDelta = (game.blackRatingDelta ?: 0) + deltaBlack,
        )
    }

    private fun loadGame(gameId: String): Game = gameRepository
        .findById(gameId)
        .orElseThrow {
            GameException(
                StompErrorCode.GAME_NOT_FOUND,
                "Game not found",
                gameId
            )
        }

    private fun processOffer(
        interaction: StompGameInteractionDto, user: User, game: Game, gameStatus: GameStatus,
    ): Game = when (interaction.action) {
        GameAction.OFFER -> {
            if (!game.status.isInProgress) {
                throw GameException(
                    StompErrorCode.GAME_NOT_STARTED,
                    "Game not in progress",
                    game.id
                )
            }

            if (game.offerNickname != null) {
                throw GameException(
                    StompErrorCode.OFFER_ALREADY_SENT,
                    "Offer has been sent",
                    game.id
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
                    StompErrorCode.UNABLE_TO_CONFIRM_OFFER,
                    "Unable to confirm the offer",
                    game.id
                )
            }

            if (game.offerNickname == user.nickname) {
                throw GameException(
                    StompErrorCode.OFFER_SENT_TO_SELF,
                    "Offer has been sent to self",
                    game.id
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
                    StompErrorCode.UNABLE_TO_CANCEL_GAME,
                    "Game can't be canceled",
                    game.id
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
                    StompErrorCode.OFFER_ALREADY_SENT,
                    "Offer has been sent",
                    game.id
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
                    StompErrorCode.UNABLE_TO_CONFIRM_OFFER,
                    "Unable to confirm the offer",
                    game.id
                )
            }

            if (game.offerNickname == user.nickname) {
                throw GameException(
                    StompErrorCode.OFFER_SENT_TO_SELF,
                    "Offer has been sent to self",
                    game.id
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
                    StompErrorCode.UNABLE_TO_CANCEL_GAME,
                    "Game can't be canceled",
                    game.id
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
                        StompErrorCode.UNABLE_TO_REVERT_MOVE,
                        "Unable to revert move",
                        processedGame.id
                    )
                }

                val lichessGame = getLichessGame(processedGame.id)

                lichessGame.undoMove()
                updateLichessGamesCache(processedGame, lichessGame)

                val movesNoLast = moves.dropLast(1)
                val gameMove = movesNoLast.lastOrNull()
                val currentSide = lichessMapper.mapToGameSide(lichessGame.currentColor)

                processedGame
                    .copy(
                        blackPlayerTime = gameMove?.blackPlayerTime ?: processedGame.lobby.time,
                        currentSide = currentSide,
                        fen = lichessGame.fen,
                        halfMoves = lichessGame.ply,
                        fullMoves = lichessGame.fullMoveNumber,
                        allMoves = processedGame.allMoves.filterNot {
                            it.roundNumber == processedGame.currentRoundNumber &&
                                it.number > (gameMove?.number ?: 0)
                        },
                        status = GameStatus.REVERT_MOVE,
                        whitePlayerTime = gameMove?.whitePlayerTime ?: processedGame.lobby.time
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

    private fun computeVideoOffsetMs(game: Game, moveTimeMs: Long): Long? =
        gameRoundRepository.findByGameIdAndNumber(game.id, game.currentRoundNumber)
            ?.recordingStartedAt
            ?.let { (moveTimeMs - it.toEpochMilli()).coerceAtLeast(0L) }

    private fun syncCurrentRound(game: Game) {
        val round = gameRoundRepository.findByGameIdAndNumber(game.id, game.currentRoundNumber)
            ?: GameRound(
                game = game,
                number = game.currentRoundNumber,
                status = game.status,
            )

        round.fen = game.fen
        round.sans = game.sans
        round.halfMoves = game.halfMoves
        round.fullMoves = game.fullMoves
        round.whitePlayerTime = game.whitePlayerTime
        round.blackPlayerTime = game.blackPlayerTime
        round.status = game.status
        round.currentSide = game.currentSide
        round.winnerSide = game.winnerSide
        round.evaluationCp = game.evaluationCp
        round.evaluationMate = game.evaluationMate
        round.evaluationDepth = game.evaluationDepth
        round.evaluationBestMove = game.evaluationBestMove
        round.evaluationEngine = game.evaluationEngine

        if (!game.status.isInProgress) {
            round.endedAt = round.endedAt ?: Instant.now()
        }

        gameRoundRepository.save(round)
    }

    private fun mapRound(game: Game, round: GameRound): GameRoundDto =
        GameRoundDto(
            number = round.number,
            status = round.status,
            fen = round.fen,
            winnerSide = round.winnerSide,
            moves = game.allMoves
                .filter { it.roundNumber == round.number }
                .sortedBy { it.number }
                .map(gameMoveMapper::mapToStompDto),
            recordingStartedAt = round.recordingStartedAt?.toEpochMilli(),
            evaluation = com.playchess2earn.chess.shared.chess.positionEvaluationDto(
                cp = round.evaluationCp,
                mate = round.evaluationMate,
                depth = round.evaluationDepth,
                bestMove = round.evaluationBestMove,
                engine = round.evaluationEngine,
            ),
        )

    private fun publishEvaluationEvent(game: Game, moveNumber: Int?) {
        val fen = game.fen ?: return

        eventPublisher.publishEvent(
            EvaluatePositionEvent(
                gameId = game.id,
                roundNumber = game.currentRoundNumber,
                moveNumber = moveNumber,
                fen = fen,
                variant = game.lobby.variant,
            )
        )
    }

    private fun validateMove(game: Game, lichessGame: LichessGame, from: Int, to: Int) {
        val hasValidMove = lichessGame.isMoveLegal(from, to)

        if (!hasValidMove) {
            throw GameException(
                StompErrorCode.MOVE_NOT_VALID,
                "Move is illegal",
                game.id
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
                StompErrorCode.MOVE_NOT_VALID,
                "Move is illegal",
                game.id
            )
        }
    }

    companion object {
        private const val CACHE_GAME_TIMERS = "timers_cache"
        private const val CACHE_GAMES = "games_cache"
        private const val CACHE_LICHESS_GAMES = "lichess_cache"
        private const val TOPIC_GAME_ID = "/topic/game/%s"
        private const val ELO_K = 32.0
    }
}
