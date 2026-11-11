package com.playchess2earn.chess.shared.web

import com.playchess2earn.chess.game.GamePresenceService
import com.playchess2earn.chess.game.GameViewerCountService
import com.playchess2earn.chess.presence.OnlinePresenceService
import com.playchess2earn.chess.shared.config.SchedulingConfig
import com.playchess2earn.chess.shared.replica.Replica
import com.playchess2earn.chess.shared.security.UserPrincipal
import com.playchess2earn.chess.spectator.SpectatorPresenceService
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.time.Instant

/**
 * The presence of every STOMP session: of the ones this replica holds, and of
 * the ones a dead replica left behind (EG-504).
 *
 * A session used to leave presence only when its replica handled its
 * DISCONNECT. A replica killed without a graceful shutdown handles none, so its
 * sessions stayed in their players' sets for good, and a player's last real
 * disconnect read as "another session is still open": no grace window, no
 * presence frame, no forfeit (GR-PRES-04). Every [sweep] now
 *
 *  - prunes the sessions of each dead replica (its mark lapsed) the way a
 *    DISCONNECT would have closed them;
 *  - reconciles this replica's own: a session Redis lists as held here that it
 *    no longer holds is closed -- a disconnect whose handling failed half-way,
 *    with the broker down (EG-509) -- and a session it holds that Redis has lost
 *    is written back -- pruned while this replica's mark had lapsed;
 *  - once, after the transition, sweeps the members written before EG-504.
 *
 * Every pass also closes this replica's sockets of auth sessions revoked
 * meanwhile, wherever the revoke was handled ([RevokedSockets], EG-537): one
 * denylist request for all of them, first, so a slow prune never holds it up.
 *
 * Closing a session is the same steps wherever it starts, so a crash's
 * departure is a departure like any other: the grace window opens from the
 * moment it is found (owner decision), the frame goes out, last seen is
 * stamped. Here because this is where presence, the games and the audience
 * meet, as in [WebSocketEventListener]: `presence` must never call `game` or
 * `spectator`, which already depend on it.
 *
 * The sweep is not locked cluster-wide (ShedLock would not make it run once
 * per period anyway, EG-530): every removal reports its transition to exactly
 * one caller, so both replicas may sweep at once.
 */
@Component
class SessionPresence(
    private val replica: Replica,
    private val sessions: StompSessions,
    private val onlinePresenceService: OnlinePresenceService,
    private val gamePresenceService: GamePresenceService,
    private val spectatorPresenceService: SpectatorPresenceService,
    private val gameViewerCountService: GameViewerCountService,
    private val revokedSockets: RevokedSockets,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(SessionPresence::class.java)

    /**
     * A session's CONNECTED went out: hold it, with the auth session its token
     * named, index it, count its player in.
     */
    fun connected(
        sessionId: String,
        principal: UserPrincipal?,
        authSessionId: String? = null,
    ) {
        if (!sessions.open(sessionId, principal, authSessionId)) {
            log.info("Session {} closed before its CONNECTED was handled: nothing to hold", sessionId)

            return
        }

        val _ = sessions.whileOpen(sessionId, ::register)
    }

    /** A session closed: let it go here first, then close everything it had in Redis. */
    fun disconnected(sessionId: String) {
        val held = sessions.close(sessionId, clock.instant())
        // Not held: its CONNECTED was never handled here, or its close is a
        // repeat. Its index entry, if any, says whose it was.
        val userId = if (held != null) held.userId else replica.sessionUser(replica.id, sessionId)

        val _ = close(replica.id, sessionId, userId, clock.instant(), onlyIfDead = false)
    }

    /**
     * A subscription to a board's audience or an arena chat: counted in under
     * its session's lock, and remembered, so that a replica pruned while it
     * lives can write it back.
     *
     * SUBSCRIBE is handled on a pool of its own and DISCONNECT where it
     * happens, so a quick close can overtake the subscribe. Under the lock a
     * subscribe that comes after its own close writes nothing; before, it
     * left a viewer no disconnect would ever remove.
     */
    fun joinAudience(
        sessionId: String,
        subscriptionId: String,
        destination: String,
    ) {
        val _ =
            sessions.whileOpen(sessionId) { session ->
                session.audience[subscriptionId] = destination

                join(session, subscriptionId, destination)
            }
    }

    /** A subscription to an audience ended (a tab left the board): forgotten here, then counted out. */
    fun leftAudience(
        sessionId: String,
        subscriptionId: String,
    ) {
        val _ = sessions.whileOpen(sessionId) { it.audience.remove(subscriptionId) }

        // The headcount first: the named list's leave pushes the new list, and
        // a push that throws must not leave a viewer behind.
        val room = gameViewerCountService.leaveSubscription(sessionId, subscriptionId)

        try {
            spectatorPresenceService.leaveSubscription(sessionId, subscriptionId)
        } catch (e: Exception) {
            log.info("Unable to publish the spectators who stayed: {}", e.message)
        }

        room?.let(gameViewerCountService::gameIdOf)?.let(::announceAudience)
    }

    /**
     * Prunes the dead replicas' sessions, reconciles this one's, and sweeps
     * the presence written before EG-504.
     *
     * Its own mark first: a replica that missed refreshes must not find itself
     * among the dead, nor be pruned by the others while it sweeps.
     */
    @Scheduled(
        fixedDelayString = "\${presence.replica.sweep-every:PT12S}",
        initialDelayString = "\${presence.replica.sweep-every:PT12S}",
        scheduler = SchedulingConfig.REALTIME_SCHEDULER,
    )
    fun sweep() {
        val _ = replica.refresh()
        val lapsed = replica.takeLapse()

        step("revoked sockets", revokedSockets::closeRevoked)
        step("prune", ::pruneDead)
        step("reconcile") { reconcile(restoreAll = lapsed) }
        step("departures", ::retryDepartures)
        step("legacy sweep", ::sweepLegacy)

        sessions.purgeClosed(clock.instant().minus(TOMBSTONE_KEPT))
    }

    private fun pruneDead() {
        replica.deadReplicas().forEach { (deadId, lastAlive) ->
            val held = replica.sessionsOf(deadId)

            if (held.isNotEmpty()) log.info("Replica {} is gone, last alive at {}: closing its {} session(s)", deadId, lastAlive, held.size)

            for ((sessionId, userId) in held) {
                // Alive after all: a pause, not a crash. It keeps what is left.
                // Checked before each session as well as inside each Lua step,
                // since the audience steps are not Lua.
                if (replica.isAlive(deadId)) return@forEach

                val closed =
                    guarded("session $sessionId of replica $deadId") {
                        close(deadId, sessionId, userId, lastAlive, onlyIfDead = true)
                    }

                if (closed == false) return@forEach
            }

            val _ = replica.forgetIfEmpty(deadId)
        }
    }

    /**
     * Holds Redis to what this replica really holds. [restoreAll] after its
     * mark had lapsed: a prune by another replica may have stopped half-way,
     * the audience gone and the member and index entry left, and nothing
     * would look missing.
     */
    private fun reconcile(restoreAll: Boolean) {
        // The index first, the sessions held after it: a session is held
        // before it is indexed, so an entry whose session is not held is
        // one that closed.
        val indexed = replica.sessionsOf(replica.id)
        val held = sessions.all()
        val heldIds = held.map { it.sessionId }.toSet()

        (indexed.keys - heldIds).forEach { sessionId ->
            log.info("Session {} is closed but was still in presence: closing it now", sessionId)

            val _ = guarded("session $sessionId") { close(replica.id, sessionId, indexed[sessionId], clock.instant(), onlyIfDead = false) }
        }

        val players = held.mapNotNull { session -> session.userId?.let { session.sessionId to it } }.toMap()
        val missing = onlinePresenceService.missingSessions(players.filterKeys { it in indexed })

        held
            .filter { restoreAll || it.sessionId !in indexed || it.sessionId in missing }
            .forEach { session ->
                log.info("Session {} is held here but was missing from presence: writing it back", session.sessionId)

                val _ = guarded("session ${session.sessionId}") { sessions.whileOpen(session.sessionId, ::restore) }
            }
    }

    /**
     * Arms the windows of every departure a failure left unhandled: the
     * database or Redis away when [wentOffline] ran, or the replica gone
     * right after the removal. Only once a departure is old enough that its
     * first attempt cannot still be running; a player back online by then
     * needs no window.
     */
    private fun retryDepartures() {
        onlinePresenceService.departuresBefore(clock.instant().minus(DEPARTURE_RETRY_AFTER)).forEach { userId ->
            if (onlinePresenceService.isOnline(userId)) {
                onlinePresenceService.departed(userId)
            } else {
                log.info("Player {} left without their grace windows armed: arming them now", userId)

                wentOffline(userId)
            }
        }
    }

    private fun sweepLegacy() {
        if (!replica.claimLegacySweep()) return

        val gone =
            try {
                onlinePresenceService.sweepUntagged()
            } catch (e: Exception) {
                replica.releaseLegacySweep()

                throw e
            }

        replica.legacySweepDone()

        log.info("Swept the presence written before EG-504: {} player(s) it held online went offline", gone.size)

        gone.forEach(::wentOffline)
    }

    /**
     * Indexes [session], then counts its player in: the index entry is
     * written before anything else of a session's, so a crash in between
     * leaves nothing the prune cannot find.
     */
    private fun register(session: StompSessions.Held) {
        replica.registerSession(session.sessionId, session.userId)

        val userId = session.userId ?: return

        // Only the transition matters: a second tab opening is not a player
        // coming back from a dropped connection.
        if (onlinePresenceService.markOnline(userId, session.sessionId)) cameOnline(userId)
    }

    /** Writes back everything [session] had: its index entry, its player and its audience. */
    private fun restore(session: StompSessions.Held) {
        register(session)

        session.audience.forEach { (subscriptionId, destination) -> join(session, subscriptionId, destination) }
    }

    private fun join(
        session: StompSessions.Held,
        subscriptionId: String,
        destination: String,
    ) {
        BOARD_AUDIENCE.matchEntire(destination)?.let { match ->
            val gameId = match.groupValues[1]

            // A player is at the board, not watching it: the page subscribes
            // for everybody, and counting him made every game its own audience.
            val isSeated = session.principal?.let { spectatorPresenceService.isSeated(gameId, it) } ?: false

            if (!isSeated) {
                gameViewerCountService.join(GameViewerCountService.gameRoom(gameId), session.sessionId, subscriptionId)
            }

            // A guest arriving moves the headcount without touching the named
            // list, so nothing else would say so -- and the board they joined
            // would go on reporting the audience it had before they got there.
            announceAudience(gameId)

            // The named list only sees accounts: it needs a nickname and a
            // rating to draw a row.
            session.principal?.let { spectatorPresenceService.join(gameId, session.sessionId, subscriptionId, it) }
        }

        // The arena chat is public, so its headcount counts guests too.
        ARENA_CHAT.matchEntire(destination)?.let { match ->
            gameViewerCountService.join(GameViewerCountService.tournamentRoom(match.groupValues[1]), session.sessionId, subscriptionId)
        }
    }

    /**
     * Closes a session, the way a DISCONNECT does: one closed here, one a dead
     * replica held, or one whose own close failed half-way.
     *
     * The audience first, the player's member next, the index entry last, so
     * a failure anywhere leaves the session indexed and the next sweep
     * finishes it. With [onlyIfDead] each Lua step checks, in the same call,
     * that [replicaId] is still dead.
     *
     * Returns false when [replicaId] turned out to be alive.
     */
    private fun close(
        replicaId: String,
        sessionId: String,
        userId: Long?,
        at: Instant,
        onlyIfDead: Boolean,
    ): Boolean {
        val games = spectatorPresenceService.leaveSession(sessionId)
        val rooms = gameViewerCountService.leaveSession(sessionId)

        val left =
            when {
                userId == null -> false
                onlyIfDead -> onlinePresenceService.pruneSession(replicaId, userId, sessionId, at) ?: return false
                else -> onlinePresenceService.markOffline(userId, sessionId)
            }

        // Their last session: only then is the player actually gone from the
        // table, and only then does a grace window start running.
        if (left && userId != null) wentOffline(userId)

        val forgotten = replica.forgetSession(replicaId, sessionId, onlyIfDead)

        (games + rooms.mapNotNull(gameViewerCountService::gameIdOf)).distinct().forEach(::announceAudience)

        return forgotten
    }

    /**
     * The removal is done and cannot be taken back: one player's failure must
     * not cost the next one theirs, and the departure stays recorded until
     * its windows are armed, for [retryDepartures].
     */
    private fun wentOffline(userId: Long) {
        try {
            gamePresenceService.playerWentOffline(userId)
            onlinePresenceService.departed(userId)
        } catch (e: Exception) {
            log.warn("Player {} went offline, but their grace windows could not be armed yet: {}", userId, e.message)
        }
    }

    private fun cameOnline(userId: Long) {
        try {
            gamePresenceService.playerCameOnline(userId)
        } catch (e: Exception) {
            log.warn("Player {} came online, but their grace windows could not be stood down: {}", userId, e.message)
        }
    }

    /** Best-effort, as in [WebSocketEventListener]: a stale number on a panel, never a lost close. */
    private fun announceAudience(gameId: String) {
        try {
            spectatorPresenceService.publishAudience(gameId)
        } catch (e: Exception) {
            log.info("Unable to publish audience for game {}: {}", gameId, e.message)
        }
    }

    private fun <T> guarded(
        what: String,
        block: () -> T,
    ): T? =
        try {
            block()
        } catch (e: Exception) {
            log.warn("Presence sweep: {} failed, the next sweep retries it: {}", what, e.toString())

            null
        }

    private fun step(
        name: String,
        block: () -> Unit,
    ) {
        val _ = guarded(name, block)
    }

    private companion object {
        /** How long a departure's first attempt is given before the sweep arms its windows. */
        val DEPARTURE_RETRY_AFTER: Duration = Duration.ofSeconds(30)

        /** How long a closed session's id is kept, against a CONNECTED handled after its close. */
        val TOMBSTONE_KEPT: Duration = Duration.ofMinutes(10)

        /** Where a board's audience subscribes: only the board page does. */
        val BOARD_AUDIENCE = Regex("/topic/game/([^/]+)/spectators")

        /** Where an arena's chat subscribes: only the tournament page does. */
        val ARENA_CHAT = Regex("/topic/tournament/([^/]+)/chat")
    }
}
