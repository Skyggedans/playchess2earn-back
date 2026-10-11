package com.playchess2earn.chess.player

import com.playchess2earn.chess.game.GameStatus
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.player.dto.PlayerPresenceRowDto
import com.playchess2earn.chess.player.dto.PlayersPresenceDto
import com.playchess2earn.chess.presence.OnlinePresenceService
import com.playchess2earn.chess.presence.PresenceProperties
import com.playchess2earn.chess.settings.UserSettingsRepository
import com.playchess2earn.chess.shared.privacy.AudiencePolicy
import com.playchess2earn.chess.shared.web.StompPushes
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Duration
import java.time.Instant

/**
 * Pushes presence changes to everyone looking at the players catalog.
 *
 * **A sweep, not a hook.** Connect and disconnect do raise events, but the move
 * into IDLE is the *absence* of activity and raises nothing at all — so
 * something has to poll for it whatever else exists. One emitter then means
 * online, idle, playing and offline can never disagree with each other, which
 * four separate call sites would eventually manage. A catalog does not need
 * sub-second presence, and every frame here costs one delivery per visitor.
 *
 * **What may go on a public topic.** Per-viewer gating is impossible on a
 * broadcast by definition, so the rule is: publish only what is already public.
 *
 * - PLAYING, for anyone. "This account is in a game right now, at this board" is
 *   already world-readable through `GET /games/live` and `/topic/games/live`,
 *   which publish both nicknames of every running board.
 * - ONLINE and IDLE, only for accounts whose `onlineVisibility` is EVERYONE.
 *   Everybody else simply does not live-update; their presence is still resolved
 *   correctly per viewer by the HTTP path on load, on pagination and on the
 *   client's reconnect refetch.
 *
 * That is a strictly smaller promise than the HTTP response makes, and it is the
 * only one that cannot leak. The tempting alternative — broadcast everything and
 * filter on the client — publishes the data to anyone holding a socket. Do not.
 *
 * The previous snapshot lives in Redis rather than a field so it survives a
 * restart and is shared behind the load balancer; only the diff is published,
 * and a tick with no changes sends nothing at all.
 */
@Service
class PlayerPresenceBroadcaster(
    private val gameRepository: GameRepository,
    private val onlinePresenceService: OnlinePresenceService,
    private val userSettingsRepository: UserSettingsRepository,
    private val presenceProperties: PresenceProperties,
    private val redis: StringRedisTemplate,
    private val pushes: StompPushes,
    private val clock: Clock,
) {
    private val inProgressStatusNames = GameStatus.entries.filter { it.isInProgress }.map { it.name }

    @Scheduled(fixedRateString = "\${player.presence.publish-rate-ms:15000}")
    @SchedulerLock(
        name = "publishPlayersPresence",
        lockAtLeastFor = "#{@lockWindows.atLeast('\${player.presence.publish-rate-ms:15000}')}",
        lockAtMostFor = "#{@lockWindows.atMost('\${player.presence.publish-rate-ms:15000}', 'PT60S')}",
    )
    fun publish() {
        val now = Instant.now(clock)
        val current = publishablePresence(now)
        val previous = redis.opsForHash<String, String>().entries(SNAPSHOT_KEY)

        val changes = current.filter { (userId, state) -> previous[userId.toString()] != state.code }
            .map { (userId, state) -> PlayerPresenceRowDto(userId, state.presence, state.gameId) }
        val departed = previous.keys.mapNotNull { it.toLongOrNull() }.filterNot { it in current }
            .map { PlayerPresenceRowDto(it, PlayerPresence.OFFLINE) }

        writeSnapshot(current, departed.map { it.userId })
        onlinePresenceService.trimActivityBefore(now.minus(ACTIVITY_RETENTION))

        val batch = changes + departed

        if (batch.isEmpty()) return

        pushes.publish(TOPIC_PLAYERS_PRESENCE, PlayersPresenceDto(changes = batch))
    }

    /** Everyone whose presence this topic is allowed to carry, and what it is. */
    private fun publishablePresence(now: Instant): Map<Long, PresenceState> {
        val playing = gameRepository.findPlayingSeats(inProgressStatusNames)
            .associate { it.userId to it.gameId }
        val connected = onlinePresenceService.onlineUserIds() - playing.keys
        val active = onlinePresenceService.activeUserIds(now.minus(presenceProperties.idleAfter))

        val public = if (connected.isEmpty()) {
            emptySet()
        } else {
            userSettingsRepository.findByUserIdIn(connected)
                .filter { it.onlineVisibility == AudiencePolicy.EVERYONE }
                .map { it.userId }
                .toSet()
        }

        return buildMap {
            playing.forEach { (userId, gameId) -> put(userId, PresenceState(PlayerPresence.PLAYING, gameId)) }
            public.forEach { userId ->
                put(
                    userId,
                    if (userId in active) {
                        PresenceState(PlayerPresence.ONLINE)
                    } else {
                        PresenceState(PlayerPresence.IDLE)
                    },
                )
            }
        }
    }

    private fun writeSnapshot(current: Map<Long, PresenceState>, departed: List<Long>) {
        val hash = redis.opsForHash<String, String>()

        if (departed.isNotEmpty()) {
            hash.delete(SNAPSHOT_KEY, *departed.map { it.toString() }.toTypedArray())
        }

        if (current.isNotEmpty()) {
            hash.putAll(SNAPSHOT_KEY, current.entries.associate { it.key.toString() to it.value.code })
        }
    }

    /**
     * One player's publishable presence. [code] is what the snapshot stores — a
     * character, not the DTO, because the snapshot is written with a plain string
     * template: the app's own `RedisTemplate` serialises hash values through the
     * polymorphic mapper and would wrap a bare string in a type envelope.
     */
    private data class PresenceState(val presence: PlayerPresence, val gameId: String? = null) {
        val code: String get() = "${presence.name.first()}${gameId?.let { ":$it" } ?: ""}"
    }

    companion object {
        const val TOPIC_PLAYERS_PRESENCE = "/topic/players/presence"

        private const val SNAPSHOT_KEY = "players:presence:last"

        /** Activity older than this can never make anyone active again. */
        private val ACTIVITY_RETENTION: Duration = Duration.ofHours(24)
    }
}
