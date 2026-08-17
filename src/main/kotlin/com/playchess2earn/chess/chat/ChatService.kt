package com.playchess2earn.chess.chat

import com.playchess2earn.chess.chat.dto.StompChatMessageDto
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.shared.event.LobbyGameCreatedEvent
import com.playchess2earn.chess.shared.event.StompSendEvent
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.web.StompErrorCode
import com.playchess2earn.chess.user.ChatMuteProvider
import com.playchess2earn.chess.user.UserService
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
    private val rateLimiter: ChatRateLimiter,
    private val limits: ChatLimitsProperties,
    private val chatMuteProvider: ChatMuteProvider,
) {
    /**
     * Everything a message must survive before it is anybody else's problem.
     *
     * Returns the text to store. Order is deliberate and is about honesty as
     * much as cost: a person who is muted is told they are muted, not that they
     * are posting too fast, so the mute check precedes the rate limit.
     *
     * With `chat.limits.enabled` false only the empty check and the mute
     * survive — a blank message is malformed input rather than a limit, and a
     * mute is a Tribunal sentence that a flood-control switch has no business
     * lifting.
     */
    private fun guard(
        userId: Long,
        raw: String,
        topic: String,
    ): String {
        val content = ChatContentPolicy.normalize(raw)

        if (content.isBlank()) {
            throw ChatException(StompErrorCode.CHAT_MESSAGE_EMPTY, "Message is empty", topic, userId)
        }

        // A sentence, not a limit, so it outlives the kill switch: turning flood
        // control off must not quietly un-mute everybody the Tribunal has
        // silenced. Checked in every room, including a player's own board — a
        // mute confined to the arena is trivially worked around.
        chatMuteProvider.muteFor(userId)?.let { mute ->
            throw ChatException(
                StompErrorCode.CHAT_MUTED,
                mute.mutedUntil?.let { "Muted until $it" } ?: "Muted",
                topic,
                userId,
            )
        }

        if (!limits.enabled) return content

        if (ChatContentPolicy.isTooLong(content, limits.maxLength)) {
            throw ChatException(
                StompErrorCode.CHAT_MESSAGE_TOO_LONG,
                "Message is longer than ${limits.maxLength} characters",
                topic,
                userId,
            )
        }

        val verdict = rateLimiter.check(userId, content)

        if (verdict != ChatRateVerdict.ALLOWED) {
            throw ChatException(
                StompErrorCode.CHAT_RATE_LIMITED,
                "Posting too fast ($verdict)",
                topic,
                userId,
            )
        }

        return content
    }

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

        val text = guard(user.id!!, content, gameChatTopic(gameId))

        val saved =
            chatRepository.saveAndFlush(
                ChatMessage(
                    type = ChatMessageType.IN_GAME,
                    content = text,
                    game = game,
                    lobbyGameId = gameId,
                    fromUser = user,
                    replyTo = resolveReplyTo(replyToId, gameId),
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

    /** Greet the table with a system note as soon as it opens for an opponent. */
    @ApplicationModuleListener
    fun onLobbyGameCreated(event: LobbyGameCreatedEvent) {
        sendSystemMessage(event.lobbyGameId, ChatSystemCode.WAITING_FOR_OPPONENT)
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

        val text = guard(user.id!!, content, spectatorChatTopic(gameId))

        val saved =
            chatRepository.saveAndFlush(
                ChatMessage(
                    type = ChatMessageType.SPECTATOR,
                    content = text,
                    game = game,
                    lobbyGameId = gameId,
                    fromUser = user,
                    replyTo = resolveReplyTo(replyToId, gameId),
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

        val text = guard(user.id!!, content, tournamentChatTopic(tournamentId))

        val saved =
            chatRepository.saveAndFlush(
                ChatMessage(
                    type = ChatMessageType.TOURNAMENT,
                    content = text,
                    lobbyGameId = tournamentId,
                    fromUser = user,
                    replyTo = resolveRoomReplyTo(replyToId, tournamentId),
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
     * message does not have.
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

    /** Load the quoted message, ignoring it unless it belongs to the same game. */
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
    }
}
