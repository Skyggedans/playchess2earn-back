package com.playchess2earn.chess.spectator

import com.playchess2earn.chess.game.GameTableService
import com.playchess2earn.chess.game.GameViewerCountService
import com.playchess2earn.chess.game.TableSeats
import com.playchess2earn.chess.shared.event.StompSendEvent
import com.playchess2earn.chess.shared.rating.playerTitleLabel
import com.playchess2earn.chess.shared.security.UserPrincipal
import com.playchess2earn.chess.spectator.dto.StompGameAudienceDto
import com.playchess2earn.chess.spectator.dto.StompSpectatorDto
import org.slf4j.LoggerFactory
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.stereotype.Service


/**
 * Tracks who is watching each game live, derived from STOMP subscriptions to
 * `/topic/game/{gameId}/spectators` rather than from LiveKit — spectators join
 * the video room as `hidden` participants, so they never appear in LiveKit's
 * participant lists.
 *
 * Presence lives in Redis (not in JVM memory) so the spectator list is the same
 * on every instance behind the load balancer — a viewer connected to node A is
 * seen by node B. Two structures per the `(sessionId, subscriptionId)` identity:
 *
 *  - `spectators:game:{gameId}`  HASH  field `{sessionId}:{subId}` -> presence,
 *    read by [snapshot]; empties auto-delete in Redis.
 *  - `spectators:session:{sessionId}`  SET of `{gameId}|{sessionId}:{subId}` so a
 *    whole socket dropping (DISCONNECT) can find and clear every game it watched.
 *
 * Neither key has a TTL (EG-504). One used to be the safety net for a node that
 * died without a DISCONNECT, but every join refreshed it, so a crashed node's
 * spectators lived on for as long as anyone else came to watch -- and were
 * credited watch-mission minutes. The replicas' sweep (`SessionPresence`)
 * now closes a dead replica's sessions, and every replica's own, through
 * [leaveSession], the way a DISCONNECT does.
 *
 * Every change re-broadcasts the full list for the affected game; the REST
 * [snapshot] gives reconnecting clients the reliable initial state.
 */
@Service
class SpectatorPresenceService(
    private val gameTableService: GameTableService,
    private val gameViewerCountService: GameViewerCountService,
    private val eventPublisher: ApplicationEventPublisher,
    private val redisTemplate: RedisTemplate<String, Any>,
) {
    private val log = LoggerFactory.getLogger(SpectatorPresenceService::class.java)

    /** Register a viewer's subscription and broadcast the updated list. */
    fun join(gameId: String, sessionId: String?, subscriptionId: String?, principal: UserPrincipal) {
        if (sessionId == null || subscriptionId == null) return

        val userId = principal.id ?: return

        // Resolves an open table as well as a started game: a table waiting for
        // an opponent has no `games` row, so loading `games` here used to drop
        // every viewer of the waiting room on the floor.
        val seats = gameTableService.seatsOf(gameId) ?: return

        // Still has to be right, not merely present: `snapshot` and `watchersOf`
        // both filter players out, so a seated player mistaken for a spectator
        // would count himself among the people watching him.
        val isPlayer = seats.seats(principal)

        val field = field(sessionId, subscriptionId)
        val gameKey = gameKey(gameId)
        val sessionKey = sessionKey(sessionId)

        redisTemplate.opsForHash<String, Any>().put(
            gameKey,
            field,
            SpectatorPresence(
                userId = userId,
                nickname = principal.user.nickname,
                rating = principal.user.rating,
                avatarUrl = principal.user.avatarUrl,
                isPlayer = isPlayer,
                title = principal.user.title,
            ),
        )
        redisTemplate.opsForSet().add(sessionKey, sessionMember(gameId, field))

        broadcast(gameId)
    }

    /**
     * Whether [principal] sits at [gameId]'s board rather than watching it.
     *
     * Asked before the headcount is written: the board page subscribes to the
     * audience topic for everyone who opens it, so without this a game nobody
     * came to watch reported its own two players as its audience (EG-721).
     */
    fun isSeated(gameId: String, principal: UserPrincipal): Boolean =
        gameTableService.seatsOf(gameId)?.seats(principal) ?: false

    private fun TableSeats.seats(principal: UserPrincipal): Boolean =
        principal.user.nickname == whiteNickname || principal.user.nickname == blackNickname

    /** Drop a single subscription (a tab left the game page) and re-broadcast. */
    fun leaveSubscription(sessionId: String?, subscriptionId: String?) {
        if (sessionId == null || subscriptionId == null) return

        val field = field(sessionId, subscriptionId)
        val sessionKey = sessionKey(sessionId)

        // The session index tells us which game this (sessionId, subId) belonged
        // to — a few entries at most, so a linear suffix match is fine.
        val member = redisTemplate.opsForSet().members(sessionKey)
            .orEmpty()
            .map { it.toString() }
            .firstOrNull { it.substringAfter('|') == field }
            ?: return

        val gameId = member.substringBefore('|')

        redisTemplate.opsForHash<String, Any>().delete(gameKey(gameId), field)
        redisTemplate.opsForSet().remove(sessionKey, member)

        broadcast(gameId)
    }

    /**
     * Drop every subscription on a closed socket, reporting the games it
     * watched so the caller can re-announce their audience.
     *
     * Announcing is the caller's, after everything else the close does: a
     * push throws while the broker is down (EG-509), and here it would cost
     * the close its remaining steps.
     */
    fun leaveSession(sessionId: String?): Set<String> {
        if (sessionId == null) return emptySet()

        val sessionKey = sessionKey(sessionId)
        val members = redisTemplate.opsForSet().members(sessionKey).orEmpty().map { it.toString() }

        if (members.isEmpty()) return emptySet()

        val affectedGames = mutableSetOf<String>()

        members.forEach { member ->
            val gameId = member.substringBefore('|')
            val field = member.substringAfter('|')

            redisTemplate.opsForHash<String, Any>().delete(gameKey(gameId), field)
            affectedGames.add(gameId)
        }

        redisTemplate.delete(sessionKey)

        return affectedGames
    }

    /**
     * Everyone signed in and watching any of [gameIds], right now.
     *
     * A *sample*, not a duration — presence is what this structure holds, and
     * there is no honest "stopped watching" moment in it: a node that dies
     * without a DISCONNECT leaves entries until the next sweep after its mark
     * lapses, 30–45 s (EG-504). A caller that wants minutes should ask
     * repeatedly and count the answers, not subtract two timestamps.
     *
     * Players are left out for the same reason [snapshot] leaves them out: they
     * are at the board, not watching it. One person on three tabs is one id,
     * because the field key is a subscription and a person is not.
     */
    fun watchersOf(gameIds: Collection<String>): Set<Long> {
        if (gameIds.isEmpty()) return emptySet()

        return gameIds
            .flatMap { redisTemplate.opsForHash<String, Any>().values(gameKey(it)) }
            .filterIsInstance<SpectatorPresence>()
            .filterNot { it.isPlayer }
            .map { it.userId }
            .toSet()
    }

    /** The current spectator list for [gameId] — the reliable REST snapshot. */
    fun snapshot(gameId: String): List<StompSpectatorDto> =
        redisTemplate.opsForHash<String, Any>().values(gameKey(gameId))
            .filterIsInstance<SpectatorPresence>()
            .filterNot { it.isPlayer }
            .distinctBy { it.userId }
            .sortedByDescending { it.rating }
            .map {
                StompSpectatorDto(
                    userId = it.userId,
                    nickname = it.nickname,
                    rating = it.rating,
                    avatarUrl = it.avatarUrl,
                    // Derived here rather than stored: an entry written before
                    // titles were carried still earns its rating's tier.
                    title = playerTitleLabel(it.title, it.rating),
                )
            }

    /**
     * Everyone watching [gameId]: the headcount, and the named rows within it.
     *
     * The count comes from the subscription tally rather than from the list
     * below, because the list can only hold accounts — it needs a nickname and
     * a rating to draw a row — and a board whose audience is mostly signed-out
     * would otherwise report itself as empty.
     */
    fun audience(gameId: String): StompGameAudienceDto =
        StompGameAudienceDto(
            viewers = gameViewerCountService.count(GameViewerCountService.gameRoom(gameId)),
            spectators = snapshot(gameId),
        )

    /**
     * Re-send the audience for [gameId].
     *
     * Public because a guest arriving changes the headcount without touching the
     * named list, so the websocket listener has to say so — [join] and the leave
     * paths below only ever run for somebody with an account.
     */
    fun publishAudience(gameId: String) = broadcast(gameId)

    private fun broadcast(gameId: String) {
        val frame = audience(gameId)

        log.debug(
            "Broadcasting {} viewer(s), {} named, for game {}",
            frame.viewers,
            frame.spectators.size,
            gameId,
        )

        eventPublisher.publishEvent(StompSendEvent(spectatorsTopic(gameId), frame))
    }

    private fun field(sessionId: String, subscriptionId: String) = "$sessionId:$subscriptionId"

    private fun sessionMember(gameId: String, field: String) = "$gameId|$field"

    private fun gameKey(gameId: String) = "$GAME_KEY_PREFIX$gameId"

    private fun sessionKey(sessionId: String) = "$SESSION_KEY_PREFIX$sessionId"

    private fun spectatorsTopic(gameId: String) = String.format(TOPIC_GAME_ID_SPECTATORS, gameId)

    companion object {
        const val TOPIC_GAME_ID_SPECTATORS = "/topic/game/%s/spectators"

        private const val GAME_KEY_PREFIX = "spectators:game:"
        private const val SESSION_KEY_PREFIX = "spectators:session:"
    }
}
