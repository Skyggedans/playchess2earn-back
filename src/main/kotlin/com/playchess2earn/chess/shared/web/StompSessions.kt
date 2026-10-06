package com.playchess2earn.chess.shared.web

import com.playchess2earn.chess.shared.security.UserPrincipal
import org.springframework.stereotype.Component
import java.util.concurrent.ConcurrentHashMap

/**
 * The STOMP sessions this JVM holds right now (EG-504).
 *
 * The one record of presence that dies with the replica, and so the reference
 * the sweep holds Redis to: what Redis says this replica holds, against what it
 * really does. A session is added when its CONNECTED goes out, before anything
 * of it is written to Redis, and removed first thing on its DISCONNECT, before
 * any call that could throw.
 *
 * Each record is also the lock its session's presence is written under. A
 * write finds the session open or writes nothing, and a close waits for a
 * write already in progress, so nothing is ever written for a session after
 * its cleanup has begun.
 */
@Component
class StompSessions {
    /** One session this replica holds. */
    class Held(
        val sessionId: String,
        val principal: UserPrincipal?,
    ) {
        /** The account behind it, or null for a guest. */
        val userId: Long? get() = principal?.id

        /** Its subscriptions to an audience, by subscription id: what a write-back restores. */
        internal val audience = LinkedHashMap<String, String>()

        internal var closed = false
    }

    private val held = ConcurrentHashMap<String, Held>()

    /** Records [sessionId] as held, by [principal] or by a guest. */
    fun open(
        sessionId: String,
        principal: UserPrincipal?,
    ) {
        held[sessionId] = Held(sessionId, principal)
    }

    /** Runs [write] under the session's lock if it is still open; null, and nothing run, if not. */
    fun <T> whileOpen(
        sessionId: String,
        write: (Held) -> T,
    ): T? {
        val session = held[sessionId] ?: return null

        synchronized(session) {
            return if (session.closed) null else write(session)
        }
    }

    /** Forgets [sessionId], once any write in progress for it is done. */
    fun close(sessionId: String): Held? {
        val session = held.remove(sessionId) ?: return null

        synchronized(session) { session.closed = true }

        return session
    }

    /** The ids of the sessions held now. */
    fun ids(): Set<String> = held.keys.toSet()

    /** The sessions held now. */
    fun all(): List<Held> = held.values.toList()
}
