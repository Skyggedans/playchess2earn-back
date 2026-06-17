package com.playchess2earn.chess.spectator

import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.shared.event.StompSendEvent
import com.playchess2earn.chess.shared.security.UserPrincipal
import com.playchess2earn.chess.spectator.dto.StompSpectatorDto
import org.slf4j.LoggerFactory
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Service
import java.util.concurrent.ConcurrentHashMap


/**
 * Tracks who is watching each game live, derived from STOMP subscriptions to
 * `/topic/game/{gameId}/spectators` rather than from LiveKit — spectators join
 * the video room as `hidden` participants, so they never appear in LiveKit's
 * participant lists.
 *
 * Presence is held in memory keyed by `(sessionId, subscriptionId)` so that a
 * single tab leaving the game page (UNSUBSCRIBE) or a whole socket dropping
 * (DISCONNECT) both clean up correctly. Every change re-broadcasts the full
 * spectator list for the affected game; the REST [snapshot] gives reconnecting
 * clients the reliable initial state.
 */
@Service
class SpectatorPresenceService(
    private val gameRepository: GameRepository,
    private val eventPublisher: ApplicationEventPublisher,
) {
    private val log = LoggerFactory.getLogger(SpectatorPresenceService::class.java)

    private data class Registration(val gameId: String, val sessionId: String, val presence: SpectatorPresence)

    /** `(sessionId, subscriptionId)` key -> registration. */
    private val registrations = ConcurrentHashMap<String, Registration>()

    /** gameId -> set of registration keys, for fast per-game snapshots. */
    private val byGame = ConcurrentHashMap<String, MutableSet<String>>()

    /** Register a viewer's subscription and broadcast the updated list. */
    fun join(gameId: String, sessionId: String?, subscriptionId: String?, principal: UserPrincipal) {
        if (sessionId == null || subscriptionId == null) return

        val userId = principal.id ?: return
        val game = gameRepository.findById(gameId).orElse(null) ?: return

        val isPlayer = principal.user.nickname == game.whitePlayerNickname ||
            principal.user.nickname == game.blackPlayerNickname

        val key = key(sessionId, subscriptionId)

        registrations[key] = Registration(
            gameId = gameId,
            sessionId = sessionId,
            presence = SpectatorPresence(
                userId = userId,
                nickname = principal.user.nickname,
                rating = principal.user.rating,
                avatarUrl = principal.user.avatarUrl,
                isPlayer = isPlayer,
            ),
        )

        byGame.computeIfAbsent(gameId) { ConcurrentHashMap.newKeySet() }.add(key)

        broadcast(gameId)
    }

    /** Drop a single subscription (a tab left the game page) and re-broadcast. */
    fun leaveSubscription(sessionId: String?, subscriptionId: String?) {
        if (sessionId == null || subscriptionId == null) return

        remove(key(sessionId, subscriptionId))?.let { broadcast(it) }
    }

    /** Drop every subscription on a closed socket and re-broadcast each game. */
    fun leaveSession(sessionId: String?) {
        if (sessionId == null) return

        registrations
            .filterValues { it.sessionId == sessionId }
            .keys
            .mapNotNull { remove(it) }
            .toSet()
            .forEach { broadcast(it) }
    }

    /** The current spectator list for [gameId] — the reliable REST snapshot. */
    fun snapshot(gameId: String): List<StompSpectatorDto> =
        byGame[gameId]
            .orEmpty()
            .mapNotNull { registrations[it]?.presence }
            .filterNot { it.isPlayer }
            .distinctBy { it.userId }
            .sortedByDescending { it.rating }
            .map { StompSpectatorDto(it.userId, it.nickname, it.rating, it.avatarUrl) }

    /** Remove a registration, returning the game it belonged to (if any). */
    private fun remove(key: String): String? {
        val registration = registrations.remove(key) ?: return null

        byGame[registration.gameId]?.let { keys ->
            keys.remove(key)

            if (keys.isEmpty()) byGame.remove(registration.gameId)
        }

        return registration.gameId
    }

    private fun broadcast(gameId: String) {
        val list = snapshot(gameId)

        log.debug("Broadcasting {} spectator(s) for game {}", list.size, gameId)

        eventPublisher.publishEvent(StompSendEvent(spectatorsTopic(gameId), list))
    }

    private fun key(sessionId: String, subscriptionId: String) = "$sessionId:$subscriptionId"

    private fun spectatorsTopic(gameId: String) = String.format(TOPIC_GAME_ID_SPECTATORS, gameId)

    companion object {
        const val TOPIC_GAME_ID_SPECTATORS = "/topic/game/%s/spectators"
    }
}
