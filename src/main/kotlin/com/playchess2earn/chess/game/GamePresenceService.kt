package com.playchess2earn.chess.game

import com.playchess2earn.chess.game.dto.StompGamePresenceDto
import com.playchess2earn.chess.presence.OnlinePresenceService
import com.playchess2earn.chess.shared.event.StompSendEvent
import com.playchess2earn.chess.shared.maintenance.MaintenanceStatePort
import org.slf4j.LoggerFactory
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.stereotype.Service
import java.time.Duration
import java.util.concurrent.TimeUnit

/**
 * Per-game view of the players' realtime presence, and the forfeit deadline that
 * follows from it.
 *
 * User-level presence already knows when someone's last session drops
 * (`OnlinePresenceService`); this maps that moment onto the games they are
 * actually playing: it records which side went dark and when their grace window
 * ends, tells the table about it, and arms the deadline the scheduler sweeps.
 * Coming back online disarms it.
 *
 * State lives in Redis so it is shared across instances: a hash per game holding
 * `side -> deadline epoch ms` (both sides can be offline at once), plus one ZSET
 * of the earliest deadline per game — the same shape the move-clock deadlines
 * use, so `GameSchedule` sweeps it the same way.
 *
 * The frame it publishes also carries the capture lapses of a Full game
 * ([GameCaptureLapses], GR-PRES-17), read beside the windows; this service
 * only reports them.
 */
@Service
class GamePresenceService(
    private val gameRepository: GameRepository,
    private val redisTemplate: RedisTemplate<String, Any>,
    private val eventPublisher: ApplicationEventPublisher,
    private val properties: GameDisconnectProperties,
    private val maintenanceState: MaintenanceStatePort,
    private val onlinePresenceService: OnlinePresenceService,
    // The capture lapses the frame carries (GR-PRES-17). Defaulted on the
    // template, as GameService's clock index is, so the tests that build this
    // service by hand get one that reads through it.
    private val captureLapses: GameCaptureLapses = GameCaptureLapses(redisTemplate),
) {
    private val log = LoggerFactory.getLogger(GamePresenceService::class.java)

    private val inProgressStatuses = GameStatus.entries.filter { it.isInProgress }

    /**
     * Arms a grace window in every live game this player is in.
     *
     * Every window first, every frame after (EG-504). With the broker down a
     * push throws where it is made (EG-509), and a window that waited behind
     * it was never armed: the player was gone, and nothing would forfeit
     * them. The caller cannot retry either, since the session that made
     * this the player's departure is already gone.
     */
    fun playerWentOffline(userId: Long) {
        if (!properties.enabled) return

        val deadline = System.currentTimeMillis() + properties.grace.toMillis()
        val games = liveGamesOf(userId)

        games.forEach { (gameId, side) ->
            redisTemplate.opsForHash<String, Any>().put(gameKey(gameId), side.name, deadline.toString())
            redisTemplate.expire(gameKey(gameId), TTL_HOURS, TimeUnit.HOURS)

            armEarliestDeadline(gameId)

            log.info("Player {} went offline in game {} as {}, forfeits at {}", userId, gameId, side, deadline)
        }

        games.forEach { (gameId, _) -> publishQuietly(gameId) }
    }

    /** Disarms this player's grace window wherever it is running; every window first, as above. */
    fun playerCameOnline(userId: Long) {
        if (!properties.enabled) return

        val disarmed =
            liveGamesOf(userId).filter { (gameId, side) ->
                val removed = redisTemplate.opsForHash<String, Any>().delete(gameKey(gameId), side.name)

                armEarliestDeadline(gameId)

                if (removed > 0) log.info("Player {} is back online in game {} as {}", userId, gameId, side)

                removed > 0
            }

        disarmed.forEach { (gameId, _) -> publishQuietly(gameId) }
    }

    /**
     * Whether the player on [side] of [game] is connected again, standing
     * their window down if so: the forfeit's last look, taken under its claim
     * (EG-504).
     *
     * Whatever armed the window -- a "came online" lost in a race, a window
     * armed while another session still held the player -- a connected player
     * is not forfeited. A session on a replica that is gone does not count.
     * The seat is this round's: seats swap every round of a series (EG-501).
     */
    fun cameBack(
        game: Game,
        side: GameSide,
    ): Boolean {
        val player = if (side == GameSide.WHITE) game.lobby.whitePlayer else game.lobby.blackPlayer
        val userId = player?.id ?: return false

        if (!onlinePresenceService.isOnline(userId)) return false

        redisTemplate.opsForHash<String, Any>().delete(gameKey(game.id), side.name)
        armEarliestDeadline(game.id)
        publishQuietly(game.id)

        log.info("Player {} is connected again in game {} as {}: their window stands down", userId, game.id, side)

        return true
    }

    /**
     * The sides currently offline in [gameId], with the epoch ms they forfeit at.
     *
     * A window stands still behind the maintenance wall (EG-505): nobody can
     * come back to a board the wall keeps them from, so the time it was up,
     * and the resume grace after it, puts the deadline back. What is stored is
     * when the window would end without a wall; the wall is left out on every
     * read, from the recorded windows, so the sweep, its index and the frame
     * the table sees all agree.
     */
    fun offlineDeadlines(gameId: String): Map<GameSide, Long> {
        val now = System.currentTimeMillis()
        val grace = properties.grace.toMillis()

        return redisTemplate
            .opsForHash<String, Any>()
            .entries(gameKey(gameId))
            .mapNotNull { (side, deadline) ->
                val parsed = runCatching { GameSide.valueOf(side) }.getOrNull()
                val at = (deadline as? String)?.toLongOrNull() ?: (deadline as? Number)?.toLong()

                if (parsed != null && at != null) parsed to at + maintenanceState.frozenMs(at - grace, now) else null
            }.toMap()
    }

    /**
     * Sweeps [gameId] again at [at]: a deadline the wall put back is not due
     * where the index said, and an entry left in the past would be swept every
     * second until it is.
     */
    fun sweepAgainAt(
        gameId: String,
        at: Long,
    ) {
        redisTemplate.opsForZSet().add(DISCONNECT_DEADLINES, gameId, at.toDouble())
    }

    /**
     * Drops all disconnect bookkeeping for a game — it is over, or no longer
     * forfeitable.
     *
     * The capture lapses are not part of it and stay where they are: this
     * also runs mid-game, for an orphaned disconnect entry, and a lapse it
     * dropped there would vanish without a frame. `GameService` drops them
     * itself with every ending and every new round.
     */
    fun clear(gameId: String) {
        redisTemplate.delete(gameKey(gameId))
        redisTemplate.opsForZSet().remove(DISCONNECT_DEADLINES, gameId)
    }

    /** The presence frame for [gameId] — what the table is told after every change. */
    fun snapshot(gameId: String): StompGamePresenceDto {
        val offline = offlineDeadlines(gameId)
        val capture = captureLapses.deadlines(gameId)

        return StompGamePresenceDto(
            id = gameId,
            whiteOnline = !offline.containsKey(GameSide.WHITE),
            blackOnline = !offline.containsKey(GameSide.BLACK),
            forfeitDeadline = offline.values.minOrNull(),
            whiteCaptureDeadline = capture[GameSide.WHITE],
            blackCaptureDeadline = capture[GameSide.BLACK],
        )
    }

    /** Pushes the current presence frame — for a client that just (re)subscribed. */
    fun publishSnapshot(gameId: String) = broadcast(gameId)

    private fun broadcast(gameId: String) {
        eventPublisher.publishEvent(
            StompSendEvent(String.format(TOPIC_GAME_ID_PRESENCE, gameId), snapshot(gameId)),
        )
    }

    /**
     * Pushes the current presence frame, after a change the caller made. A
     * frame that cannot go out costs the table a stale dot, never a window or
     * a lapse.
     */
    fun publishQuietly(gameId: String) {
        try {
            broadcast(gameId)
        } catch (e: Exception) {
            log.warn("Unable to publish presence for game {}: {}", gameId, e.message)
        }
    }

    /**
     * Keeps the ZSET holding the *earliest* deadline of the game, so one sweep
     * entry per game is enough however many sides are dark; drops the entry once
     * nobody is offline.
     */
    private fun armEarliestDeadline(gameId: String) {
        val earliest = offlineDeadlines(gameId).values.minOrNull()

        if (earliest == null) {
            redisTemplate.opsForZSet().remove(DISCONNECT_DEADLINES, gameId)
        } else {
            redisTemplate.opsForZSet().add(DISCONNECT_DEADLINES, gameId, earliest.toDouble())
        }
    }

    /** Every live game this user plays, paired with the side they play. */
    private fun liveGamesOf(userId: Long): List<Pair<String, GameSide>> =
        gameRepository
            .findAllOfPlayer(userId, inProgressStatuses)
            .mapNotNull { game ->
                val side =
                    when (userId) {
                        game.lobby.whitePlayer?.id -> GameSide.WHITE
                        game.lobby.blackPlayer?.id -> GameSide.BLACK
                        else -> null
                    }

                side?.let { game.id to it }
            }

    private fun gameKey(gameId: String) = "$KEY_PREFIX$gameId"

    companion object {
        private const val KEY_PREFIX = "game_disconnect:"
        private const val TOPIC_GAME_ID_PRESENCE = "/topic/game/%s/presence"
        private val TTL_HOURS = Duration.ofHours(6).toHours()

        /** ZSET of `gameId -> earliest forfeit deadline`, swept by `GameSchedule`. */
        const val DISCONNECT_DEADLINES = "game_disconnect_deadlines"
    }
}
