package com.playchess2earn.chess.shared.web

import com.playchess2earn.chess.shared.security.UserPrincipal
import org.springframework.stereotype.Component
import java.time.Instant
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
 *
 * A closed session leaves a tombstone, kept for a while ([purgeClosed]): in
 * relay mode the CONNECTED event is published on the outbound thread, and the
 * socket can close on its own thread meanwhile. A CONNECTED handled after its
 * own DISCONNECT would otherwise hold the session again, for good. Session ids
 * are never reused, so a tombstone refuses nothing else.
 */
@Component
class StompSessions {
    /** One session this replica holds. */
    class Held(
        val sessionId: String,
        val principal: UserPrincipal?,
        /**
         * The auth session its token named at the handshake, or null for a
         * socket opened without a token or with one from before sessions: what
         * a revoke closes the socket by (EG-537).
         */
        val authSessionId: String? = null,
    ) {
        /** The account behind it, or null for a guest. */
        val userId: Long? get() = principal?.id

        /** Its subscriptions to an audience, by subscription id: what a write-back restores. */
        internal val audience = LinkedHashMap<String, String>()

        internal var closed = false
    }

    private class Closed(
        val at: Instant,
    )

    /** Each session id: [Held] while open, [Closed] for a while after. */
    private val entries = ConcurrentHashMap<String, Any>()

    /**
     * Records [sessionId] as held, by [principal] or by a guest, opened with
     * the token of [authSessionId]. False when it has already closed: its
     * CONNECTED came after its DISCONNECT.
     */
    fun open(
        sessionId: String,
        principal: UserPrincipal?,
        authSessionId: String? = null,
    ): Boolean {
        val previous = entries.putIfAbsent(sessionId, Held(sessionId, principal, authSessionId))

        return previous == null || previous is Held
    }

    /** Runs [write] under the session's lock if it is still open; null, and nothing run, if not. */
    fun <T> whileOpen(
        sessionId: String,
        write: (Held) -> T,
    ): T? {
        val session = entries[sessionId] as? Held ?: return null

        synchronized(session) {
            return if (session.closed) null else write(session)
        }
    }

    /** Forgets [sessionId], once any write in progress for it is done, and leaves its tombstone. */
    fun close(
        sessionId: String,
        at: Instant,
    ): Held? {
        val session = entries.put(sessionId, Closed(at)) as? Held ?: return null

        synchronized(session) { session.closed = true }

        return session
    }

    /** Drops the tombstones of sessions closed before [before]. */
    fun purgeClosed(before: Instant) {
        val _ = entries.values.removeIf { it is Closed && it.at.isBefore(before) }
    }

    /** The sessions held now. */
    fun all(): List<Held> = entries.values.filterIsInstance<Held>()
}
