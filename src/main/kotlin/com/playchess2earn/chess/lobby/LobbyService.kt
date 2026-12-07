package com.playchess2earn.chess.lobby

import org.slf4j.LoggerFactory
import org.springframework.data.domain.PageRequest
import java.util.Date
import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.playchess2earn.chess.lobby.dto.*
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.responsible.ResponsibleGuard
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.event.*
import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.exception.CodedApiException
import com.playchess2earn.chess.user.AccountLockProvider
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserService
import com.playchess2earn.chess.user.isBot
import com.playchess2earn.chess.user.isService
import com.playchess2earn.chess.shared.geo.GeoGuard
import org.springframework.context.ApplicationEventPublisher
import org.springframework.context.annotation.Lazy
import org.springframework.data.domain.Pageable
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.http.HttpStatus
import org.springframework.modulith.events.ApplicationModuleListener
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import java.util.*
import java.util.function.Consumer

@Service
class LobbyService(
    private val lobbyRepository: LobbyRepository,
    private val lobbyMapper: LobbyMapper,
    private val moneyService: MoneyService,
    private val eventPublisher: ApplicationEventPublisher,
    private val objectMapper: ObjectMapper,
    private val redisTemplate: RedisTemplate<String, Any>,
    private val userService: UserService,
    private val userRepository: UserRepository,
    private val accountLockProvider: AccountLockProvider,
    private val recordingPolicy: RecordingPolicy,
    private val geoGuard: GeoGuard,
    private val responsibleGuard: ResponsibleGuard,
    private val limits: LobbyLimitsProperties,
    private val antiCheat: AntiCheatProperties,
    private val seatCapture: SeatCaptureService,
    private val fullSeats: FullSeatGuard,
    @param:Lazy private val self: LobbyService,
) {
    /**
     * A locked account may not start or join a game. Deliberately NOT wired into
     * `UserPrincipal.isAccountNonLocked` — a locked player MUST be able to log
     * in and read the lockout screen, and returning false there makes Spring
     * throw `LockedException` at authentication.
     *
     * Not applied to [cancelGame] / [cancelAllChallenges]: a locked player must
     * be able to withdraw from pending challenges. Blocking an exit strands
     * their opponents and their stake — that is a bug, not enforcement.
     */
    private fun requireUnlocked(user: User) {
        // getAuthenticatedUser's String-principal branch hands back a transient,
        // unsaved User with a null id. Treat as unlocked rather than NPE — that
        // path has no persisted account to lock.
        val userId = user.id ?: return

        if (accountLockProvider.lockFor(userId) != null) {
            throw ApiException(HttpStatus.LOCKED, "Your account is locked")
        }
    }

    /**
     * A service account — the deploy canary's player — plays only the other
     * service account, for nothing, by private challenge. Their games are
     * hidden from every public list, and a hidden game against a real player
     * would be one that player cannot find again; a stake would move money
     * for a game nobody is watching.
     */
    private fun requireServicePairing(
        user: User,
        createDto: LobbyGameCreateDto,
    ) {
        if (!user.isService) return

        val opponent = createDto.nicknameToChallenge?.let { userRepository.findByNickname(it) }

        if (createDto.type != GameType.CHALLENGE || createDto.bet.signum() != 0 || opponent?.isService != true) {
            throw ApiException(HttpStatus.BAD_REQUEST, SERVICE_ACCOUNTS_ONLY)
        }
    }

    /** The other half of [requireServicePairing]: a service account's board seats only service accounts. */
    private fun requireServicePairing(
        user: User,
        lobby: LobbyGame,
    ) {
        if (user.isService != lobby.creator.isService) {
            throw ApiException(HttpStatus.BAD_REQUEST, SERVICE_ACCOUNTS_ONLY)
        }
    }

    /**
     * Caps how many staked games two accounts may set up together in a day.
     *
     * A rate limit, not an accusation: two people who genuinely enjoy playing
     * each other are nowhere near ten staked boards a day against one specific
     * opponent, while a pair using the platform to move money is well past it.
     * Raising the cost of that is worth more than catching it afterwards.
     *
     * Only staked direct challenges count — a challenge is where a player names
     * their opponent, which is the arranged half of the problem. Casual games
     * are untouched, and so is the matchmaking pool, which has its own
     * repeat-pairing cooldown.
     */
    private fun requirePairChallengeAllowance(
        creator: User,
        lobbyGame: LobbyGame,
    ) {
        if (!antiCheat.enabled || !limits.enabled) return
        if (lobbyGame.bet <= BigDecimal.ZERO) return

        val creatorId = creator.id ?: return
        val opponentId = userRepository.findByNickname(lobbyGame.nicknameToChallenge!!)?.id ?: return
        val since = Date.from(Instant.now().minus(Duration.ofDays(1)))

        val played = lobbyRepository.countStakedPairGamesSince(creatorId, opponentId, since)

        if (played >= limits.maxStakedChallengesPerPairPerDay) {
            throw ApiException(
                HttpStatus.BAD_REQUEST,
                "You have played this opponent for stakes too many times today",
            )
        }
    }

    /**
     * GR-PRES-18 for [user]: asks, takes their claim and asks again. Needs the
     * caller's transaction, which holds the claim until it ends. Public
     * because a Full rematch is held to the same rule.
     *
     * The first answer takes no lock, so a player who plainly holds a Full
     * seat is refused without queueing on anything. The second is the one
     * that counts: of two Full requests by one player at the same moment, the
     * later waits on the claim until the earlier commits, then sees the seat
     * it took. Called before any lobby row is locked and before any money
     * moves.
     *
     * A user with no id — the transient principal [requireUnlocked] tolerates
     * — holds no seat and is not asked.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    fun requireFullSeatFree(user: User) {
        val userId = user.id ?: return

        fullSeats.requireNoneHeld(userId)
        fullSeats.claim(userId)
        fullSeats.requireNoneHeld(userId)
    }

    /**
     * Stores [user]'s declaration for their seat at [lobby] (GR-PRES-17): the
     * consent record, written in the transaction that seats them so that it
     * commits with the seat or not at all. An Off board, or a seat that
     * declared nothing, stores nothing ([SeatCaptureService.declare]).
     */
    private fun declareSeat(
        lobby: LobbyGame,
        user: User,
        screenCapable: Boolean?,
    ) {
        val userId = user.id ?: return

        seatCapture.declare(lobby, userId, screenCapable)
    }

    @ApplicationModuleListener
    fun onNotificationInviteDeclined(event: NotificationInviteDeclinedEvent) {
        val user =
            userRepository.findById(event.declinedByUserId).orElseThrow {
                ApiException(HttpStatus.NOT_FOUND, "User ${event.declinedByUserId} not found")
            }

        self.cancelGame(user, event.lobbyGameId)
    }

    fun getGames(
        user: User?,
        pageable: Pageable,
        filter: LobbyFilterDto,
    ): LobbyResponseDto {
        val requestedFilter =
            if (filter.nickname == "@me" && user != null) {
                filter.copy(
                    nickname = user.nickname,
                )
            } else {
                filter
            }

        val cachedFilters =
            redisTemplate
                .opsForHash<String, LobbyFilterDto>()
                .entries(CACHE_FILTER_NAME)
                .entries

        val filterTopic =
            cachedFilters
                .find { (_, filterEntry) ->
                    val existingFilter =
                        objectMapper.convertValue(filterEntry, LobbyFilterDto::class.java)
                    val resultingFilter = combineFilters(existingFilter, requestedFilter)

                    requestedFilter == resultingFilter
                }?.let {
                    String.format(TOPIC_LOBBY_FILTER_ID, it.key)
                }
                ?: run {
                    val filterId = UUID.randomUUID()

                    redisTemplate
                        .opsForHash<String, LobbyFilterDto>()
                        .put(CACHE_FILTER_NAME, filterId.toString(), requestedFilter)

                    redisTemplate.expire(CACHE_FILTER_NAME, Duration.ofMinutes(10))
                    String.format(TOPIC_LOBBY_FILTER_ID, filterId)
                }

        val games = lobbyRepository.filter(pageable, requestedFilter)
        // Every board's seats in one lookup for the page (EG-511).
        val seats = lobbyMapper.seatsOf(games.content)

        return games
            .map {
                val lobbyGameDto = lobbyMapper.mapToDto(it, seats)

                // Rank within the waiting list — the same population
                // `setGameCommission` reports back, so a row's "#5 of 23" and
                // the number a boost returns describe one ordering. It used to
                // rank over every public game of any status, which is why a
                // 23-game lobby showed ranks up to #57 and the top places
                // belonged to games that had already been accepted.
                lobbyGameDto.copy(
                    position = lobbyRepository.findPosition(lobbyGameDto.id, LobbyGameStatus.WAIT.name),
                )
            }.let {
                LobbyResponseDto(
                    topicFilterName = filterTopic,
                    page = it,
                )
            }
    }

    fun getGame(id: String): LobbyGameDto =
        lobbyRepository
            .findById(id)
            .orElseThrow {
                ApiException(HttpStatus.NOT_FOUND, "Lobby game $id not found")
            }.let {
                lobbyMapper.mapToDto(it)
            }

    /**
     * The bots (EG-882) are played from the bot page, for nothing and
     * unrated: a bot posts no board, and a challenge naming one — which would
     * be a game with a stake, a rating band and an acceptance a bot never
     * gives — is refused.
     */
    private fun requireNoBot(
        user: User,
        createDto: LobbyGameCreateDto,
    ) {
        if (user.isBot) throw ApiException(HttpStatus.BAD_REQUEST, BOTS_PLAY_FROM_THE_BOT_PAGE)

        val challenged = createDto.nicknameToChallenge?.let { userRepository.findByNickname(it) } ?: return

        if (challenged.isBot) throw ApiException(HttpStatus.BAD_REQUEST, BOTS_PLAY_FROM_THE_BOT_PAGE)
    }

    @Transactional
    fun createGame(
        user: User,
        createDto: LobbyGameCreateDto,
    ): LobbyGameDto {
        requireUnlocked(user)
        requireServicePairing(user, createDto)
        requireNoBot(user, createDto)

        geoGuard.requireStakesAllowed(createDto.bet)
        responsibleGuard.requireStakeAllowed(user.id, createDto.bet)

        // A stake can never be negative. `@DecimalMin` on the DTO says the same
        // at the edge, but for the same reason the commission floor is repeated
        // here: anything reaching the service directly would walk past it, and a
        // negative bet is only spent one step later -- `acceptGame` hands it to
        // `moneyService.reserve`, which subtracts it and so pays the joiner.
        if (createDto.bet < BigDecimal.ZERO) {
            throw ApiException(HttpStatus.BAD_REQUEST, "Bet cannot be negative")
        }

        recordingPolicy.requireRecordingFor(createDto.bet, createDto.recordable)

        val lobbyGame =
            LobbyGame(
                bet = createDto.bet,
                creator = user,
                creatorNickname = user.nickname,
                nicknameToChallenge = createDto.nicknameToChallenge,
                recordable = createDto.recordable,
                side = createDto.side,
                time = createDto.time,
                timeIncrement = createDto.timeIncrement,
                timeLimit = createDto.timeLimit,
                type = createDto.type,
                ratingRangeMin = createDto.ratingRangeMin,
                ratingRangeMax = createDto.ratingRangeMax,
                variant = createDto.variant,
            ).let {
                chooseSide(user, it)
            }

        if (lobbyGame.type == GameType.CHALLENGE) {
            if (lobbyRepository.existsByCreatorNicknameAndNicknameToChallengeAndStatus(
                    lobbyGame.creatorNickname,
                    lobbyGame.nicknameToChallenge!!,
                    LobbyGameStatus.WAIT,
                )
            ) {
                throw CodedApiException(
                    HttpStatus.BAD_REQUEST,
                    ApiErrorCode.CHALLENGE_ALREADY_SENT,
                    "Challenge is already created",
                )
            }

            requirePairChallengeAllowance(user, lobbyGame)
        }

        // The last refusal, and the only one that queues: on the creator's own
        // Full-seat claim, never on a board or on money (GR-PRES-18).
        if (createDto.recordable) {
            requireFullSeatFree(user)
        }

        val saved = lobbyRepository.saveAndFlush(lobbyGame)

        declareSeat(saved, user, createDto.screenCapable)

        return lobbyMapper
            .mapToDto(saved)
            .let {
                moneyService.reserve(user, it.id, it.bet)

                it.copy(
                    position = lobbyRepository.findPosition(it.id, LobbyGameStatus.WAIT.name),
                )
            }.also {
                if (it.type == GameType.CHALLENGE) {
                    val userToChallenge = userService.getUser(it.nicknameToChallenge!!)

                    eventPublisher.publishEvent(
                        LobbyGameInvitedEvent(userToChallenge.id!!, it.id),
                    )
                } else {
                    // Challenges are private to the challenged user — the invite
                    // notification carries them; never broadcast over the public
                    // lobby topics.
                    updatePositionFromFilterAndSend(it)
                    eventPublisher.publishEvent(StompSendEvent(TOPIC_LOBBY, lobbyMapper.mapToStompDto(it)))
                }

                eventPublisher.publishEvent(LobbyGameCreatedEvent(it.id))
            }
    }

    @Transactional
    fun acceptGame(
        user: User,
        id: String,
        screenCapable: Boolean? = null,
    ): LobbyGameDto {
        requireUnlocked(user)

        // GR-PRES-18, answered and claimed before the row lock: no path that
        // holds a lobby row asks for a claim. A board that is not there reads
        // null and falls through to the locked read, which answers 404.
        if (lobbyRepository.findRecordableById(id) == true) {
            requireFullSeatFree(user)
        }

        // Under the row lock, before any money moves: of two accepts the second
        // waits here for the first to commit, then finds the board taken (EG-507).
        val lobby =
            lobbyRepository.findByIdForUpdate(id)
                ?: throw ApiException(HttpStatus.NOT_FOUND, "Lobby game $id not found")

        if (lobby.status != LobbyGameStatus.WAIT) {
            throw ApiException(HttpStatus.BAD_REQUEST, "Lobby game is accepted")
        }

        if (lobby.creatorNickname == user.nickname) {
            throw ApiException(HttpStatus.BAD_REQUEST, "Unable to accept game")
        }

        if (lobby.type == GameType.CHALLENGE && lobby.nicknameToChallenge != user.nickname) {
            throw ApiException(HttpStatus.BAD_REQUEST, "Unable to accept game")
        }

        requireServicePairing(user, lobby)

        // GR-PRES-19: the range its creator set is the board's rule, checked
        // before any money moves.
        LobbyRatingBand(lobby).requireAdmits(user.rating)

        // The one that gets forgotten. Joining somebody else's staked board is the
        // same act as posting one, and it is the path a blocked visitor reaches
        // from a shared lobby link.
        geoGuard.requireStakesAllowed(lobby.bet)
        // Joining somebody else's staked board is the same act as posting
        // one, so it meets the same cap.
        responsibleGuard.requireStakeAllowed(user.id, lobby.bet)

        moneyService.reserve(user, lobby.id, lobby.bet)

        return chooseFreeSide(user, lobby)
            .copy(
                status = LobbyGameStatus.ACCEPTED,
                acceptedNickname = user.nickname,
            ).let {
                lobbyRepository.saveAndFlush(it)
            }.let {
                // No declaration from the notification bell: the seat is
                // stored as undeclared and still met the rule above.
                declareSeat(it, user, screenCapable)
                eventPublisher.publishEvent(LobbyGameAcceptedEvent(user.id!!, it.id))
                eventPublisher.publishEvent(LobbyGameReadyToStartEvent(it.id))
                lobbyMapper.mapToDto(it)
            }.also {
                if (it.type == GameType.PUBLIC) {
                    eventPublisher.publishEvent(StompSendEvent(TOPIC_LOBBY, lobbyMapper.mapToStompDto(it)))
                }
            }
    }

    /**
     * What joining a staked board checks, for a stake taken on a board already
     * played: a staked rematch escrows both stakes again (`GameService`,
     * GR-SCORE-08), which makes every further round a new wager. A player who
     * could not join a new board for [bet] — locked, over a loss limit,
     * self-excluded, short of the money — cannot play another round of this
     * one either. Throws what a join throws.
     *
     * All of it but the region, by the owner's decision of 2026-10-02
     * (EG-491): a series keeps the admission its first round was given at the
     * join, and `GAME_MAX_STAKED_ROUNDS` caps how long it runs. [GeoGuard] is
     * not asked at all, rather than asked and left to answer ALLOWED because a
     * rematch arrives over STOMP, off a request — so a STOMP session that one
     * day carries its client's address cannot start refusing rematches without
     * a decision to. Nor is this a join's check: [createGame] and [acceptGame]
     * ask the region themselves.
     */
    fun requireMayStake(
        user: User,
        bet: BigDecimal,
    ) {
        requireUnlocked(user)
        responsibleGuard.requireStakeAllowed(user.id, bet)

        if (!moneyService.hasMoneyOnBalance(user, bet)) {
            throw ApiException(HttpStatus.BAD_REQUEST, "Not enough money")
        }
    }

    /**
     * Opens a game the arena decided on.
     *
     * Deliberately a lobby game rather than a `Game` built directly: everything
     * that has to happen when two players sit down — the LiveKit room, the
     * recording, the running-games push — already hangs off
     * [LobbyGameReadyToStartEvent], and duplicating that in `tournament` would
     * mean maintaining two versions of "a game started".
     *
     * It is never listed and never accepted: it is saved already ACCEPTED with
     * both seats filled. It carries no stake of its own — the tournament holds
     * the money — which is why the game is rated on [GameType.TOURNAMENT]
     * rather than on a bet.
     *
     * [organizer] is the creator only as provenance. A pairing has no human who
     * created it, and `LobbyGame.creator` is non-null.
     */
    @Transactional
    fun createTournamentPairing(
        tournamentId: String,
        organizer: User,
        white: User,
        black: User,
        variant: GameVariant,
        timeLimit: GameTimeLimit,
        timeMs: Int,
        timeIncrementMs: Int,
        recordable: Boolean,
    ): LobbyGame {
        val lobbyGame =
            LobbyGame(
                bet = BigDecimal.ZERO,
                creator = organizer,
                creatorNickname = white.nickname,
                acceptedNickname = black.nickname,
                recordable = recordable,
                side = GameSideSelection.WHITE,
                time = timeMs,
                timeIncrement = timeIncrementMs,
                timeLimit = timeLimit,
                variant = variant,
                whitePlayer = white,
                blackPlayer = black,
                status = LobbyGameStatus.ACCEPTED,
                type = GameType.TOURNAMENT,
                tournamentId = tournamentId,
            )

        return lobbyRepository.saveAndFlush(lobbyGame).also {
            eventPublisher.publishEvent(LobbyGameReadyToStartEvent(it.id))
        }
    }

    /**
     * Opens a game the pairing engine decided on.
     *
     * A lobby game for the same reason a tournament pairing is one — everything
     * that has to happen when two players sit down hangs off
     * [LobbyGameReadyToStartEvent] — but unlike a tournament game this one is an
     * ordinary staked [GameType.PUBLIC] game, because that is exactly what it is:
     * two strangers playing for money at agreed terms. Nothing about it should
     * rate, settle or display differently from a game found by hand on the board.
     *
     * Born [LobbyGameStatus.ACCEPTED] with both seats filled, which is also why
     * it can never appear on the board: the board lists WAIT rows. There is no
     * window in which someone could accept a pairing that was never offered to
     * them.
     *
     * [creator] is the white player as provenance only. A pairing has no human
     * who created it, and `LobbyGame.creator` is non-null.
     *
     * Each seat stores the declaration its search was made with
     * ([whiteScreenCapable], [blackScreenCapable]). No Full-seat claim is taken
     * here (GR-PRES-18): each search took its player's claim, and the pairing
     * is that same seat.
     */
    @Transactional
    fun createMatchmakingPairing(
        white: User,
        black: User,
        bet: BigDecimal,
        variant: GameVariant,
        timeLimit: GameTimeLimit,
        timeMs: Int,
        timeIncrementMs: Int,
        recordable: Boolean,
        whiteScreenCapable: Boolean? = null,
        blackScreenCapable: Boolean? = null,
    ): LobbyGame {
        val lobbyGame =
            LobbyGame(
                bet = bet,
                creator = white,
                creatorNickname = white.nickname,
                acceptedNickname = black.nickname,
                recordable = recordable,
                side = GameSideSelection.WHITE,
                time = timeMs,
                timeIncrement = timeIncrementMs,
                timeLimit = timeLimit,
                variant = variant,
                whitePlayer = white,
                blackPlayer = black,
                status = LobbyGameStatus.ACCEPTED,
                type = GameType.PUBLIC,
            )

        return lobbyRepository.saveAndFlush(lobbyGame).also {
            declareSeat(it, white, whiteScreenCapable)
            declareSeat(it, black, blackScreenCapable)
            eventPublisher.publishEvent(LobbyGameReadyToStartEvent(it.id))
        }
    }

    /**
     * Opens a game against one of the platform's bots, or between two of them
     * for the showcase (EG-882).
     *
     * A lobby game for the reason a tournament pairing is one: everything
     * that has to happen when two players sit down hangs off
     * [LobbyGameReadyToStartEvent]. Free — nothing is escrowed, and with no
     * stake and no arena it is unrated ([isRated]) — unrecorded, and a
     * [GameType.CHALLENGE] born [LobbyGameStatus.ACCEPTED], so it is never
     * listed on the board and nobody else can take a seat. [creator] is the
     * player who asked (the white bot on a showcase board); the challenge
     * names the other seat, and the side stored is the creator's.
     */
    @Transactional
    fun createBotPairing(
        white: User,
        black: User,
        creator: User,
        variant: GameVariant,
        timeLimit: GameTimeLimit,
        timeMs: Int,
        timeIncrementMs: Int,
    ): LobbyGame {
        val creatorIsWhite = creator.nickname == white.nickname
        val lobbyGame =
            LobbyGame(
                bet = BigDecimal.ZERO,
                creator = creator,
                creatorNickname = creator.nickname,
                nicknameToChallenge = if (creatorIsWhite) black.nickname else white.nickname,
                acceptedNickname = if (creatorIsWhite) black.nickname else white.nickname,
                recordable = false,
                side = if (creatorIsWhite) GameSideSelection.WHITE else GameSideSelection.BLACK,
                time = timeMs,
                timeIncrement = timeIncrementMs,
                timeLimit = timeLimit,
                variant = variant,
                whitePlayer = white,
                blackPlayer = black,
                status = LobbyGameStatus.ACCEPTED,
                type = GameType.CHALLENGE,
            )

        return lobbyRepository.saveAndFlush(lobbyGame).also {
            eventPublisher.publishEvent(LobbyGameReadyToStartEvent(it.id))
        }
    }

    @Transactional
    fun setGameCommission(
        user: User,
        priorityDto: LobbyCommissionDto,
    ): LobbyGameDto {
        requireUnlocked(user)

        val lobby =
            lobbyRepository.findByIdForUpdate(priorityDto.id)
                ?: throw ApiException(HttpStatus.NOT_FOUND, "Lobby not found")

        if (lobby.status != LobbyGameStatus.WAIT) {
            throw ApiException(
                HttpStatus.BAD_REQUEST,
                "Lobby game not found in the waiting list",
            )
        }

        // Commission is the owner's own bid for priority. Without this the caller
        // could reserve THEIR money against SOMEONE ELSE'S lobby id — reordering a
        // stranger's row, and sending the refund to the wrong person on cancel.
        if (lobby.creatorNickname != user.nickname) {
            throw ApiException(HttpStatus.FORBIDDEN, "Only the creator can boost this game")
        }

        // A bid can only ever go up. `@DecimalMin` on the DTO says the same thing
        // at the edge, but the annotation only fires on the `@Valid` controller
        // boundary — anything calling the service directly would walk straight
        // past it into `reserve`, where a negative amount is subtracted from the
        // balance and so pays the caller.
        if (priorityDto.commission <= BigDecimal.ZERO) {
            throw ApiException(HttpStatus.BAD_REQUEST, "Commission must be positive")
        }

        if (!moneyService.hasMoneyOnBalance(user, priorityDto.commission)) {
            throw ApiException(HttpStatus.BAD_REQUEST, "Not enough money")
        }

        moneyService.reserve(user, lobby.id, priorityDto.commission)

        val raised = lobby.commission.add(priorityDto.commission)

        return lobby
            .copy(
                commission = raised,
            ).let {
                lobbyMapper.mapToDto(lobbyRepository.saveAndFlush(it))
            }.let {
                it.copy(
                    position = lobbyRepository.findPosition(it.id, LobbyGameStatus.WAIT.name),
                )
            }.also {
                updatePositionFromFilterAndSend(it)
                tellTheOutbid(lobby.id, lobby.commission, raised, user)
            }
    }

    /**
     * Tells the players this boost pushed down that they have slipped
     * (EG-372).
     *
     * The boost panel promises it where the money is asked for — "another
     * player can boost past you. We'll tell you if you slip, so you can decide
     * whether to top up" — and until now nothing did. Only the owners of games
     * holding a bid of their own hear it: a game nobody boosted slips whenever
     * anybody posts one, and that is not news.
     *
     * Published inside the transaction, as every other lobby event is, so a
     * boost that does not commit tells nobody.
     */
    private fun tellTheOutbid(
        boostedId: String,
        from: BigDecimal,
        to: BigDecimal,
        booster: User,
    ) {
        lobbyRepository
            .findOutbidByBoost(boostedId, from, to)
            .forEach { outbid ->
                val ownerId = outbid.creator.id ?: return@forEach

                if (ownerId == booster.id) return@forEach

                eventPublisher.publishEvent(LobbyGameOutbidEvent(ownerId, outbid.id, booster.id!!, to))
            }
    }

    @Transactional
    fun cancelGame(
        user: User,
        id: String,
    ) {
        val lobby =
            lobbyRepository.findByIdForUpdate(id)
                ?: throw ApiException(HttpStatus.NOT_FOUND, "Lobby not found")

        if (lobby.status != LobbyGameStatus.WAIT) {
            throw ApiException(HttpStatus.BAD_REQUEST, "Lobby is accepted")
        }

        if (!(lobby.creatorNickname == user.nickname || lobby.nicknameToChallenge == user.nickname)) {
            throw ApiException(HttpStatus.BAD_REQUEST, "Lobby cannot be canceled")
        }

        // Whether the escrow moved is only for callers that show a balance; a cancel does not.
        val _ = moneyService.cancelReserve(id)

        lobby
            .copy(
                status = LobbyGameStatus.CANCELED,
            ).let {
                lobbyRepository.saveAndFlush(it)
            }.also {
                if (it.type == GameType.PUBLIC) {
                    eventPublisher.publishEvent(StompSendEvent(TOPIC_LOBBY, lobbyMapper.mapToStompDto(it)))
                }

                eventPublisher.publishEvent(LobbyGameCanceledEvent(user.id!!, it.id))
            }
    }

    /**
     * Cancels the open boards created before [cutoff], and answers how many.
     *
     * A board nobody came to used to wait for ever, its creator's stake frozen
     * with it (EG-721). Each board goes in a transaction of its own, through
     * [self]: one that fails — or is joined while the sweep runs — costs that
     * board and no other. A page at a time, so a backlog drains over a few
     * runs instead of holding one long transaction.
     */
    fun expireStaleGames(cutoff: Instant): Int =
        lobbyRepository
            .findWaitingIdsCreatedBefore(Date.from(cutoff), PageRequest.of(0, STALE_SWEEP_PAGE))
            .count { id ->
                runCatching { self.expireGame(id, cutoff) }
                    .onFailure { log.warn("Could not expire lobby board {}: {}", id, it.message) }
                    .getOrDefault(false)
            }

    /**
     * Cancels one board that has waited since before [cutoff], the way its
     * creator would: the stake comes back and the row leaves the lobby.
     *
     * Re-read under the row lock, because the sweep read its id a moment ago:
     * a board joined or cancelled since, or one that is not old after all, is
     * left alone and answers false. See [expireGameIf].
     */
    @Transactional
    fun expireGame(
        id: String,
        cutoff: Instant,
    ): Boolean = expireGameIf(id) { it.createdAt?.toInstant()?.isBefore(cutoff) == true }

    /**
     * Cancels one open board the way its creator would, when [isExpired] says
     * so of the row read under its lock: the stake comes back and the row
     * leaves the lobby, with the same lobby frame a manual cancel sends.
     *
     * The one cancellation every sweep goes through — the stale one (EG-721)
     * and the one for boards whose creator has gone (EG-780) — so none of them
     * has a money path of its own. A board joined or cancelled since its id
     * was read, or one [isExpired] no longer holds for, answers false.
     */
    @Transactional
    fun expireGameIf(
        id: String,
        isExpired: (LobbyGame) -> Boolean,
    ): Boolean {
        val lobby = lobbyRepository.findByIdForUpdate(id) ?: return false

        if (lobby.status != LobbyGameStatus.WAIT) return false

        if (!isExpired(lobby)) return false

        // Whether the escrow moved is only for callers that show a balance.
        val _ = moneyService.cancelReserve(id)

        val cancelled = lobbyRepository.saveAndFlush(lobby.copy(status = LobbyGameStatus.CANCELED))

        if (cancelled.type == GameType.PUBLIC) {
            eventPublisher.publishEvent(StompSendEvent(TOPIC_LOBBY, lobbyMapper.mapToStompDto(cancelled)))
        }

        // In the creator's name: it is their board that closed, and whoever
        // was challenged to it is told the same thing a manual cancel says.
        userRepository.findByNickname(cancelled.creatorNickname)?.id?.let {
            eventPublisher.publishEvent(LobbyGameCanceledEvent(it, cancelled.id))
        }

        return true
    }

    @Transactional
    fun cancelAllChallenges(user: User) {
        val lobbyGames =
            lobbyRepository.findByCreatorNicknameAndTypeAndStatus(
                user.nickname,
                GameType.CHALLENGE,
                LobbyGameStatus.WAIT,
            )

        // The list is read without a lock, and an accept may have taken one of
        // them since: each is read again under its lock and left alone unless
        // it is still waiting. In id order, so two of these never lock the same
        // rows in opposite orders.
        lobbyGames.sortedBy { it.id }.forEach(
            Consumer { listed: LobbyGame ->
                val lobby =
                    lobbyRepository.findByIdForUpdate(listed.id)?.takeIf { it.status == LobbyGameStatus.WAIT }
                        ?: return@Consumer

                val _ = moneyService.cancelReserve(lobby.id)

                lobby
                    .copy(
                        status = LobbyGameStatus.CANCELED,
                    ).let {
                        lobbyRepository.saveAndFlush(it)
                    }.also {
                        eventPublisher.publishEvent(LobbyGameCanceledEvent(user.id!!, it.id))
                    }
            },
        )
    }

    fun getIncomingChallenges(user: User): List<LobbyGameDto> =
        lobbyRepository
            .findByNicknameToChallengeAndTypeAndStatusOrderByCreatedAtDesc(
                user.nickname,
                GameType.CHALLENGE,
                LobbyGameStatus.WAIT,
            ).map {
                lobbyMapper.mapToDto(it)
            }

    /**
     * The challenges [user] sent that nobody has answered yet, newest first:
     * what the sender's "Waiting for an answer" list and the players board's
     * "Sent" draw from, and what `DELETE /lobby/{id}` withdraws (EG-800).
     */
    fun getOutgoingChallenges(user: User): List<LobbyGameDto> =
        lobbyMapper.mapToDtos(
            lobbyRepository.findByCreatorNicknameAndTypeAndStatusOrderByCreatedAtDesc(
                user.nickname,
                GameType.CHALLENGE,
                LobbyGameStatus.WAIT,
            ),
        )

    private fun chooseSide(
        user: User,
        lobby: LobbyGame,
    ): LobbyGame =
        when (lobby.side) {
            GameSideSelection.BLACK -> {
                lobby.copy(
                    blackPlayer = user,
                )
            }

            GameSideSelection.WHITE -> {
                lobby.copy(
                    whitePlayer = user,
                )
            }

            else -> {
                if (Math.random() > 0.5) {
                    lobby.copy(
                        blackPlayer = user,
                    )
                } else {
                    lobby.copy(
                        whitePlayer = user,
                    )
                }
            }
        }

    private fun chooseFreeSide(
        user: User,
        lobby: LobbyGame,
    ): LobbyGame =
        if (lobby.blackPlayer == null) {
            lobby.copy(
                blackPlayer = user,
            )
        } else {
            lobby.copy(
                whitePlayer = user,
            )
        }

    private fun updatePositionFromFilterAndSend(lobbyGameDto: LobbyGameDto) {
        val lobbyFilterDto = lobbyMapper.mapToFilter(lobbyGameDto)

        val cachedFilters =
            redisTemplate
                .opsForHash<String, LobbyFilterDto>()
                .entries(CACHE_FILTER_NAME)
                .entries

        for ((filterId, filterEntry) in cachedFilters) {
            val filterDto = objectMapper.convertValue(filterEntry, LobbyFilterDto::class.java)
            val resultFilter = combineFilters(filterDto, lobbyFilterDto)

            if (filterDto == resultFilter) {
                lobbyGameDto
                    .copy(
                        position =
                            lobbyRepository.findPosition(
                                lobbyGameDto.id,
                                LobbyGameStatus.WAIT.name,
                            ),
                    ).also {
                        eventPublisher.publishEvent(
                            StompSendEvent(
                                String.format(TOPIC_LOBBY_FILTER_ID, filterId),
                                lobbyMapper.mapToStompDto(it),
                            ),
                        )
                    }
            }
        }
    }

    private fun combineFilters(
        firstFilter: LobbyFilterDto,
        secondFilter: LobbyFilterDto,
    ): LobbyFilterDto {
        try {
            val firstFilterJson = objectMapper.writeValueAsString(firstFilter)
            val secondFilterJson = objectMapper.writeValueAsString(secondFilter)
            val firstFilterNode = objectMapper.readTree(firstFilterJson)
            val secondFilterJsonNode = objectMapper.readTree(secondFilterJson)
            val resultNode = objectMapper.createObjectNode()

            firstFilterNode.fieldNames().forEachRemaining { fieldName: String? ->
                val childNode1 = firstFilterNode[fieldName]
                val childNode2 = secondFilterJsonNode[fieldName]

                if (childNode1 != null && childNode2 != null && !childNode1.isNull &&
                    !childNode2.isNull && childNode1 == childNode2
                ) {
                    resultNode.set<JsonNode>(fieldName, childNode1)
                }
            }

            return objectMapper.treeToValue(resultNode, LobbyFilterDto::class.java)
        } catch (e: JsonProcessingException) {
            throw RuntimeException(e)
        }
    }

    companion object {
        private val log = LoggerFactory.getLogger(LobbyService::class.java)

        /** Boards one run of the stale sweep cancels; a backlog drains over several. */
        private const val STALE_SWEEP_PAGE = 200

        const val SERVICE_ACCOUNTS_ONLY = "Service accounts play only each other"
        const val BOTS_PLAY_FROM_THE_BOT_PAGE = "Bots are played from the bot page, not challenged"
        private const val TOPIC_LOBBY = "/topic/lobby"
        private const val TOPIC_LOBBY_FILTER_ID = "/topic/lobby/filter/%s"
        private const val CACHE_FILTER_NAME = "filters"
    }
}
