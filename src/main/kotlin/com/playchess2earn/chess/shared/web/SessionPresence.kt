package com.playchess2earn.chess.shared.web

import com.playchess2earn.chess.game.GamePresenceService
import com.playchess2earn.chess.game.GameViewerCountService
import com.playchess2earn.chess.presence.OnlinePresenceService
import com.playchess2earn.chess.shared.replica.Replica
import com.playchess2earn.chess.shared.security.UserPrincipal
import com.playchess2earn.chess.spectator.SpectatorPresenceService
import org.springframework.stereotype.Component
import java.time.Clock

/** Presence of the sessions this replica holds, and of the dead replicas' (EG-504). Skeleton: the tests come first. */
@Component
class SessionPresence(
    private val replica: Replica,
    private val sessions: StompSessions,
    private val onlinePresenceService: OnlinePresenceService,
    private val gamePresenceService: GamePresenceService,
    private val spectatorPresenceService: SpectatorPresenceService,
    private val gameViewerCountService: GameViewerCountService,
    private val clock: Clock,
) {
    fun connected(
        sessionId: String,
        principal: UserPrincipal?,
    ) = Unit

    fun disconnected(sessionId: String) = Unit

    fun sweep() = Unit
}
