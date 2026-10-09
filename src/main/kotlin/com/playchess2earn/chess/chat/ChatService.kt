package com.playchess2earn.chess.chat

import com.playchess2earn.chess.chat.dto.StompChatMessageDto
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.shared.event.LobbyGameCreatedEvent
import com.playchess2earn.chess.shared.event.StompSendEvent
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.web.StompErrorCode
import com.playchess2earn.chess.user.UserService
import org.slf4j.LoggerFactory
import org.springframework.context.ApplicationEventPublisher
import org.springframework.http.HttpStatus
import org.springframework.modulith.events.ApplicationModuleListener
import org.springframework.security.core.Authentication
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

@Service
class ChatService(
    private val chatRepository: ChatRepository,
    private val chatMapper: ChatMapper,
    private val gameRepository: GameRepository,
    private val userService: UserService,
    private val eventPublisher: ApplicationEventPublisher,
    private val limits: ChatLimitsProperties,
    private val postingGuard: ChatPostingGuard,
) {
    private val log = LoggerFactory.getLogger(ChatService::class.java)

    /** @see ChatPostingGuard — the order of these checks is load-bearing. */
    private fun guard(
        userId: Long,
        raw: String,
        topic: String,
        replyTo: ChatMessage?,
    ): String = postingGuard.check(userId, raw, topic, replyTo)

    /** Persist an in-game message from a player and broadcast it to the players' topic. */
    @Transactional
    fun sendGameMessage(
        authentication: Authentication,
        gameId: String,
        content: String,
        replyToId: String? = null,
    ) {
        val user = userService.getAuthenticatedUser(authentication)
        val game =
            gameRepository.findById(gameId).orElseThrow {
                ApiException(HttpStatus.NOT_FOUND, "Game $gameId not found")
            }

        if (game.whitePlayerNickname != user.nickname && game.blackPlayerNickname != user.nickname) {
            throw ChatException(
                StompErrorCode.USER_NOT_IN_GAME,
                "No access to chat",
                gameChatTopic(gameId),
                user.id,
            )
        }

        val replyTo = resolveReplyTo(replyToId, gameId)
        val text = guard(user.id!!, content, gameChatTopic(gameId), replyTo)

        val saved =
            chatRepository.saveAndFlush(
                ChatMessage(
                    type = ChatMessageType.IN_GAME,
                    content = text,
                    game = game,
                    lobbyGameId = gameId,
                    fromUser = user,
                    replyTo = replyTo,
                ),
            )

        eventPublisher.publishEvent(
            StompSendEvent(gameChatTopic(gameId), listOf(chatMapper.mapToStompDto(saved))),
        )
    }

    /**
     * Post a SYSTEM message into a game's chat. Unlike player/spectator messages
     * this does not require a started [Game] — during the waiting phase only the
     * lobby exists — so it attaches to the game when present and always keys on
     * the stable lobby/game id. The localized text is rendered by the client from
     * [code] + [params]; content carries the server fallback. Broadcast to both
     * the players' and spectators' rooms so everyone sees it.
     */
    @Transactional
    fun sendSystemMessage(
        gameId: String,
        code: ChatSystemCode,
        params: Map<String, String> = emptyMap(),
    ) {
        val game = gameRepository.findById(gameId).orElse(null)

        val saved =
            chatRepository.saveAndFlush(
                ChatMessage(
                    type = ChatMessageType.SYSTEM,
                    content = code.render(params),
                    systemCode = code.code,
                    params = params,
                    game = game,
                    lobbyGameId = gameId,
                    fromUser = null,
                ),
            )

        val payload = listOf(chatMapper.mapToStompDto(saved))

        eventPublisher.publishEvent(StompSendEvent(gameChatTopic(gameId), payload))
        eventPublisher.publishEvent(StompSendEvent(spectatorChatTopic(gameId), payload))
    }

    /**
     * Greet the table with a system note as soon as it opens for an opponent:
     * once, and only while it is still open.
     *
     * The event can come round again, minutes late -- resubmitted after this
     * failed, or after the replica running it stopped before Modulith marked
     * it complete (EG-510). A second greeting would repeat the first, and one
     * that lands after the game has started would tell the players they are
     * still waiting (the owner's decision, 2026-10-09: no effect, a WARN).
     */
    @ApplicationModuleListener
    fun onLobbyGameCreated(event: LobbyGameCreatedEvent) {
        val code = ChatSystemCode.WAITING_FOR_OPPONENT

        if (gameRepository.existsById(event.lobbyGameId)) {
            log.warn("Lobby {} already has its game; no {} line", event.lobbyGameId, code.code)

            return
        }

        if (chatRepository.existsByLobbyGameIdAndTypeAndSystemCode(event.lobbyGameId, ChatMessageType.SYSTEM, code.code)) {
            log.warn("Lobby {} already has its {} line; its event was delivered again", event.lobbyGameId, code.code)

            return
        }

        sendSystemMessage(event.lobbyGameId, code)
    }

    /** Persist a spectator message and broadcast it to the spectators' topic. */
    @Transactional
    fun sendSpectatorMessage(
        authentication: Authentication,
        gameId: String,
        content: String,
        replyToId: String? = null,
    ) {
        val user = userService.getAuthenticatedUser(authentication)
        val game =
            gameRepository.findById(gameId).orElseThrow {
                ApiException(HttpStatus.NOT_FOUND, "Game $gameId not found")
            }

        val replyTo = resolveReplyTo(replyToId, gameId)
        val text = guard(user.id!!, content, spectatorChatTopic(gameId), replyTo)

        val saved =
            chatRepository.saveAndFlush(
                ChatMessage(
                    type = ChatMessageType.SPECTATOR,
                    content = text,
                    game = game,
                    lobbyGameId = gameId,
                    fromUser = user,
                    replyTo = replyTo,
                ),
            )

        eventPublisher.publishEvent(
            StompSendEvent(spectatorChatTopic(gameId), listOf(chatMapper.mapToStompDto(saved))),
        )
    }

    /**
     * Persist a message in a tournament's arena-wide room.
     *
     * Reuses the chat table rather than growing a second implementation: the
     * room key column is already a plain string and the game association is
     * already nullable, because SYSTEM messages have always been posted before
     * a Game row exists. All a new room needed was a type.
     *
     * Membership is not checked. A tournament page is public and its chat is
     * part of watching one; gating it on registration would silence the
     * spectators the arena exists to attract.
     */
    @Transactional
    fun sendTournamentMessage(
        authentication: Authentication,
        tournamentId: String,
        content: String,
        replyToId: String? = null,
    ) {
        val user = userService.getAuthenticatedUser(authentication)

        // The room key is the destination's own path segment, so a client can
        // name anything; one no tournament could have is refused before it
        // reaches the insert, where it used to fail on the room column (EG-500).
        if (tournamentId.length > TOURNAMENT_ID_MAX_LENGTH) {
            throw ChatException(StompErrorCode.CHAT_ROOM_UNKNOWN, "No such room", tournamentChatTopic(tournamentId), user.id)
        }

        val replyTo = resolveRoomReplyTo(replyToId, tournamentId)
        val text = guard(user.id!!, content, tournamentChatTopic(tournamentId), replyTo)

        val saved =
            chatRepository.saveAndFlush(
                ChatMessage(
                    type = ChatMessageType.TOURNAMENT,
                    content = text,
                    lobbyGameId = tournamentId,
                    fromUser = user,
                    replyTo = replyTo,
                ),
            )

        eventPublisher.publishEvent(
            StompSendEvent(tournamentChatTopic(tournamentId), listOf(chatMapper.mapToStompDto(saved))),
        )
    }

    @Transactional(readOnly = true)
    fun getTournamentHistory(tournamentId: String): List<StompChatMessageDto> = getHistory(tournamentId, ChatMessageType.TOURNAMENT)

    /**
     * Load the quoted message, ignoring it unless it is in the same room.
     *
     * Keys on the room rather than the game association, which a tournament
     * message does not have. Resolved before the guard, which refuses a reply
     * to a hidden message in its place among the other checks.
     */
    private fun resolveRoomReplyTo(
        replyToId: String?,
        roomKey: String,
    ): ChatMessage? {
        if (replyToId == null) return null

        return chatRepository
            .findById(UUID.fromString(replyToId))
            .orElse(null)
            ?.takeIf { it.lobbyGameId == roomKey }
    }

    /**
     * Load the quoted message, ignoring it unless it belongs to the same game.
     * The guard refuses it when it is hidden.
     */
    private fun resolveReplyTo(
        replyToId: String?,
        gameId: String,
    ): ChatMessage? {
        if (replyToId == null) return null

        return chatRepository
            .findById(UUID.fromString(replyToId))
            .orElse(null)
            ?.takeIf { it.game?.id == gameId }
    }

    /**
     * The chat history for [gameId], fetched over REST as the reliable initial
     * snapshot on (re)load — live messages then arrive over STOMP. The players'
     * and spectators' rooms are kept separate by message type.
     */
    @Transactional(readOnly = true)
    fun getGameHistory(gameId: String): List<StompChatMessageDto> = getHistory(gameId, ChatMessageType.IN_GAME)

    @Transactional(readOnly = true)
    fun getSpectatorHistory(gameId: String): List<StompChatMessageDto> = getHistory(gameId, ChatMessageType.SPECTATOR)

    /**
     * The tail of a room, oldest-first for the client.
     *
     * SYSTEM messages are shown in every room, so they come back alongside the
     * room's own type. The query takes the *newest* N — the end of a long
     * conversation is the part worth loading — and the result is reversed into
     * reading order. There is no "load older": the rooms are transient and the
     * design draws a scrolling log with no history control.
     */
    private fun getHistory(
        gameId: String,
        type: ChatMessageType,
    ): List<StompChatMessageDto> =
        chatRepository
            .findTop200ByLobbyGameIdAndTypeInAndHiddenFalseOrderByCreatedAtDesc(
                gameId,
                listOf(type, ChatMessageType.SYSTEM),
            ).take(limits.historySize)
            .asReversed()
            .map { chatMapper.mapToStompDto(it) }

    private fun gameChatTopic(gameId: String) = String.format(TOPIC_GAME_ID_CHAT, gameId)

    private fun spectatorChatTopic(gameId: String) = String.format(TOPIC_GAME_ID_CHAT_SPECTATORS, gameId)

    private fun tournamentChatTopic(tournamentId: String) = String.format(TOPIC_TOURNAMENT_CHAT, tournamentId)

    companion object {
        private const val TOPIC_GAME_ID_CHAT = "/topic/game/%s/chat"
        private const val TOPIC_GAME_ID_CHAT_SPECTATORS = "/topic/game/%s/chat/spectators"
        private const val TOPIC_TOURNAMENT_CHAT = "/topic/tournament/%s/chat"

        /** The width of tournaments.id; generated ids are 12. */
        private const val TOURNAMENT_ID_MAX_LENGTH = 16
    }
}
