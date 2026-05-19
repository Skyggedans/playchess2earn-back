package com.playchess2earn.chess.service.impl

import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.playchess2earn.chess.dto.*
import com.playchess2earn.chess.entity.LobbyGame
import com.playchess2earn.chess.entity.User
import com.playchess2earn.chess.entity.copy
import com.playchess2earn.chess.enums.GameSideSelection
import com.playchess2earn.chess.enums.GameType
import com.playchess2earn.chess.enums.LobbyGameStatus
import com.playchess2earn.chess.event.StompSendEvent
import com.playchess2earn.chess.exception.ApiException
import com.playchess2earn.chess.mapper.LobbyMapper
import com.playchess2earn.chess.mapper.UserMapper
import com.playchess2earn.chess.repository.LobbyRepository
import com.playchess2earn.chess.service.*
import org.springframework.context.ApplicationEventPublisher
import org.springframework.context.annotation.Lazy
import org.springframework.data.domain.Pageable
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Duration
import java.util.*
import java.util.function.Consumer

@Service
class LobbyServiceImpl(
    private val lobbyRepository: LobbyRepository,
    private val lobbyMapper: LobbyMapper,
    private val moneyService: MoneyService,
    private val eventPublisher: ApplicationEventPublisher,
    private val gameService: GameService,
    private val objectMapper: ObjectMapper,
    private val redisTemplate: RedisTemplate<String, Any>,
    private val userMapper: UserMapper,
    private val userService: UserService,
    @param:Lazy private val notificationService: NotificationService
) : LobbyService {
    override fun getGames(
        user: User,
        pageable: Pageable,
        filter: LobbyFilterDto,
    ): LobbyResponseDto {
        val requestedFilter = if (filter.nickname == "@me") {
            filter.copy(
                nickname = user.nickname
            )
        } else {
            filter
        }

        val cachedFilters = redisTemplate
            .opsForHash<String, LobbyFilterDto>()
            .entries(CACHE_FILTER_NAME)
            .entries

        val filterTopic = cachedFilters
            .find { (_, filterEntry) ->
                val existingFilter =
                    objectMapper.convertValue(filterEntry, LobbyFilterDto::class.java)
                val resultingFilter = combineFilters(existingFilter, requestedFilter)

                requestedFilter == resultingFilter
            }
            ?.let {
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

        return lobbyRepository
            .filter(pageable, requestedFilter)
            .map {
                val lobbyGameDto = lobbyMapper.mapToDto(it)
                val lobbyFilterDto = lobbyMapper.mapToFilter(lobbyGameDto)

                lobbyGameDto.copy(
                    position = lobbyRepository.findFilterPosition(lobbyFilterDto, lobbyGameDto.id)
                )
            }
            .let {
                LobbyResponseDto(
                    topicFilterName = filterTopic,
                    page = it
                )
            }
    }

    override fun getGame(id: String): LobbyGameDto =
        lobbyRepository
            .findById(id)
            .orElseThrow {
                ApiException(HttpStatus.NOT_FOUND, "Lobby game $id not found")
            }
            .let {
                lobbyMapper.mapToDto(it)
            }

    @Transactional
    override fun createGame(user: User, createDto: LobbyGameCreateDto): LobbyGameDto {
        val lobbyGame = LobbyGame(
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
            variant = createDto.variant
        ).let {
            chooseSide(user, it)
        }

        if (lobbyGame.type == GameType.CHALLENGE) {
            if (lobbyRepository.existsByCreatorNicknameAndNicknameToChallengeAndStatus(
                    lobbyGame.creatorNickname, lobbyGame.nicknameToChallenge!!, LobbyGameStatus.WAIT
                )
            ) {
                throw ApiException(HttpStatus.BAD_REQUEST, "Challenge is already created")
            }
        }

        return lobbyRepository
            .saveAndFlush(lobbyGame)
            .let {
                lobbyMapper.mapToDto(it)
            }
            .let {
                moneyService.reserve(user, it.id, it.bet)

                it.copy(
                    position = lobbyRepository.findPosition(it.id, LobbyGameStatus.WAIT.name)
                )
            }
            .also {
                if (it.type == GameType.CHALLENGE) {
                    eventPublisher.publishEvent(
                        StompSendEvent(
                            String.format(TOPIC_LOBBY_CHALLENGE_TO, it.nicknameToChallenge),
                            lobbyMapper.mapToStompDto(it)
                        )
                    )

                    val userToChallenge = userService.getUser(it.nicknameToChallenge!!)

                    notificationService.sendInviteToGame(
                        userMapper.mapToEntity(userToChallenge),
                        lobbyGame
                    )
                }

                updatePositionFromFilterAndSend(it)
                eventPublisher.publishEvent(StompSendEvent(TOPIC_LOBBY, lobbyMapper.mapToStompDto(it)))
            }
    }

    @Transactional
    override fun acceptGame(user: User, id: String): LobbyGameDto {
        val lobby = lobbyRepository.findById(id).orElseThrow {
            ApiException(HttpStatus.NOT_FOUND, "Lobby game $id not found")
        }

        if (lobby.status != LobbyGameStatus.WAIT) {
            throw ApiException(HttpStatus.BAD_REQUEST, "Lobby game is accepted")
        }

        if (lobby.creatorNickname == user.nickname) {
            throw ApiException(HttpStatus.BAD_REQUEST, "Unable to accept game")
        }

        moneyService.reserve(user, lobby.id, lobby.bet)

        return chooseFreeSide(user, lobby)
            .copy(
                status = LobbyGameStatus.ACCEPTED,
                acceptedNickname = user.nickname
            )
            .let {
                lobbyRepository.saveAndFlush(it)
            }
            .let {
                notificationService.sendGameAccepted(user, it)
                gameService.createGame(it)
                lobbyMapper.mapToDto(it)
            }
            .also {
                eventPublisher.publishEvent(StompSendEvent(TOPIC_LOBBY, lobbyMapper.mapToStompDto(it)))
            }
    }

    @Transactional
    override fun setGameCommission(user: User, priorityDto: LobbyCommissionDto): LobbyGameDto {
        val lobby = lobbyRepository.findById(priorityDto.id).orElseThrow {
            ApiException(HttpStatus.NOT_FOUND, "Lobby not found")
        }

        if (lobby.status != LobbyGameStatus.WAIT) {
            throw ApiException(
                HttpStatus.BAD_REQUEST,
                "Lobby game not found in the waiting list"
            )
        }

        if (!moneyService.hasMoneyOnBalance(user, priorityDto.commission)) {
            throw ApiException(HttpStatus.BAD_REQUEST, "Not enough money")
        }

        moneyService.reserve(user, lobby.id, priorityDto.commission)

        return lobby
            .copy(
                commission = lobby.commission.add(priorityDto.commission)
            )
            .let {
                lobbyMapper.mapToDto(lobbyRepository.saveAndFlush(it))
            }
            .let {
                it.copy(
                    position = lobbyRepository.findPosition(it.id, LobbyGameStatus.WAIT.name)
                )
            }
            .also {
                updatePositionFromFilterAndSend(it)
            }
    }

    @Transactional
    override fun cancelGame(user: User, id: String) {
        val lobby = lobbyRepository.findById(id).orElseThrow {
            ApiException(HttpStatus.NOT_FOUND, "Lobby not found")
        }

        if (lobby.status != LobbyGameStatus.WAIT) {
            throw ApiException(HttpStatus.BAD_REQUEST, "Lobby is accepted")
        }

        if (!(lobby.creatorNickname == user.nickname || lobby.nicknameToChallenge == user.nickname)) {
            throw ApiException(HttpStatus.BAD_REQUEST, "Lobby cannot be canceled")
        }

        moneyService.cancelReserve(id)

        lobby
            .copy(
                status = LobbyGameStatus.CANCELED
            )
            .let {
                lobbyRepository.saveAndFlush(it)
            }
            .also {
                eventPublisher.publishEvent(StompSendEvent(TOPIC_LOBBY, lobbyMapper.mapToStompDto(it)))
            }
    }

    @Transactional
    override fun cancelAllChallenges(user: User) {
        val lobbyGames = lobbyRepository.findByCreatorNicknameAndTypeAndStatus(
            user.nickname, GameType.CHALLENGE, LobbyGameStatus.WAIT
        )

        lobbyGames.forEach(Consumer { lobby: LobbyGame ->
            if (!(lobby.creatorNickname == user.nickname || lobby.nicknameToChallenge == user.nickname)) {
                throw ApiException(HttpStatus.BAD_REQUEST, "Lobby cannot be canceled")
            }

            moneyService.cancelReserve(lobby.id)

            lobby
                .copy(
                    status = LobbyGameStatus.CANCELED
                )
                .let {
                    lobbyRepository.saveAndFlush(it)
                }
                .also {
                    eventPublisher.publishEvent(StompSendEvent(TOPIC_LOBBY, lobbyMapper.mapToStompDto(it)))
                }
        })
    }

    private fun chooseSide(user: User, lobby: LobbyGame): LobbyGame =
        when (lobby.side) {
            GameSideSelection.BLACK -> lobby.copy(
                blackPlayer = user
            )

            GameSideSelection.WHITE -> lobby.copy(
                whitePlayer = user
            )

            else -> {
                if (Math.random() > 0.5) {
                    lobby.copy(
                        blackPlayer = user
                    )
                } else {
                    lobby.copy(
                        whitePlayer = user
                    )
                }
            }
        }

    private fun chooseFreeSide(user: User, lobby: LobbyGame): LobbyGame =
        if (lobby.blackPlayer == null) {
            lobby.copy(
                blackPlayer = user
            )
        } else {
            lobby.copy(
                whitePlayer = user
            )
        }

    private fun updatePositionFromFilterAndSend(lobbyGameDto: LobbyGameDto) {
        val lobbyFilterDto = lobbyMapper.mapToFilter(lobbyGameDto)

        val cachedFilters = redisTemplate
            .opsForHash<String, LobbyFilterDto>()
            .entries(CACHE_FILTER_NAME)
            .entries

        for ((filterId, filterEntry) in cachedFilters) {
            val filterDto = objectMapper.convertValue(filterEntry, LobbyFilterDto::class.java)
            val resultFilter = combineFilters(filterDto, lobbyFilterDto)

            if (filterDto == resultFilter) {
                lobbyGameDto
                    .copy(
                        position = lobbyRepository.findFilterPosition(
                            resultFilter,
                            lobbyGameDto.id
                        )
                    ).also {
                        eventPublisher.publishEvent(
                            StompSendEvent(
                                String.format(TOPIC_LOBBY_FILTER_ID, filterId),
                                lobbyMapper.mapToStompDto(it)
                            )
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
        private const val TOPIC_LOBBY = "/topic/lobby"
        private const val TOPIC_LOBBY_FILTER_ID = "/topic/lobby/filter/%s"
        private const val TOPIC_LOBBY_CHALLENGE_TO = "/topic/lobby/challenge/%s"
        private const val CACHE_FILTER_NAME = "filters"
    }
}