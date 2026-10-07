package com.playchess2earn.chess.shared.web

import com.playchess2earn.chess.GameRule
import com.playchess2earn.chess.MutableClock
import com.playchess2earn.chess.RedisTest
import com.playchess2earn.chess.game.GamePresenceService
import com.playchess2earn.chess.game.GameViewerCountService
import com.playchess2earn.chess.presence.OnlinePresenceService
import com.playchess2earn.chess.presence.UserPresenceRepository
import com.playchess2earn.chess.shared.replica.Replica
import com.playchess2earn.chess.shared.replica.ReplicaProperties
import com.playchess2earn.chess.shared.security.JwtProperties
import com.playchess2earn.chess.shared.security.UserPrincipal
import com.playchess2earn.chess.shared.security.jwt.TokenDenylistService
import com.playchess2earn.chess.spectator.SpectatorPresenceService
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.BDDMockito.willThrow
import org.mockito.Mockito.clearInvocations
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockingDetails
import org.mockito.Mockito.never
import org.mockito.Mockito.spy
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.springframework.messaging.Message
import org.springframework.messaging.MessageChannel
import org.springframework.messaging.simp.stomp.StompCommand
import org.springframework.messaging.simp.stomp.StompHeaderAccessor
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * What happens to the sessions of a replica that crashed (EG-504).
 *
 * A session left presence only when its replica handled its DISCONNECT. A
 * replica killed without a graceful shutdown handles none, so its sessions
 * stayed in their users' sets for good. A player's last real disconnect then
 * read as "another session is still open": no grace window, no presence frame,
 * no forfeit. Now every live replica prunes the sessions of the dead ones the
 * way a disconnect would, and reconciles its own with what it really holds.
 *
 * Each [Node] is one replica: its own mark, its own sessions, one shared Redis.
 */
class SessionPresenceTest : RedisTest() {
    private val start = Instant.parse("2026-10-06T12:00:00Z")
    private val clock = MutableClock(start)
    private val repository = mock(UserPresenceRepository::class.java)
    private val denylist =
        TokenDenylistService(
            redisTemplate,
            JwtProperties(secretKey = "test-secret", accessTokenExpireInHours = 24, refreshTokenExpireInHours = 168),
        )

    private inner class Node {
        val replica: Replica = spy(Replica(redisTemplate, ReplicaProperties(), clock))
        val sessions = StompSessions()
        val online = OnlinePresenceService(redisTemplate, repository, replica, clock)
        val games: GamePresenceService = mock(GamePresenceService::class.java)
        val spectators: SpectatorPresenceService = mock(SpectatorPresenceService::class.java)
        val viewers: GameViewerCountService = mock(GameViewerCountService::class.java)

        /** What this replica sent its own sockets, past the broker. */
        val sent = mutableListOf<Message<*>>()

        val outbound =
            object : MessageChannel {
                override fun send(
                    message: Message<*>,
                    timeout: Long,
                ): Boolean = sent.add(message)
            }

        val presence =
            SessionPresence(replica, sessions, online, games, spectators, viewers, RevokedSockets(sessions, denylist, outbound), clock)

        init {
            replica.refresh()
        }

        /** The sockets this replica told, with an ERROR frame, that their auth session is revoked. */
        fun toldRevoked(): List<String?> =
            sent
                .map(StompHeaderAccessor::wrap)
                .filter { it.command == StompCommand.ERROR && it.message.orEmpty().startsWith(RevokedSockets.SESSION_REVOKED) }
                .map { it.sessionId }

        /** The JVM is gone: no DISCONNECT is ever handled, and the mark expires. */
        fun crash() {
            redisTemplate.delete(Replica.markKey(replica.id))
        }
    }

    private fun principal(id: Long) =
        UserPrincipal(User(id = id, email = "u$id@example.com", nickname = "u$id", roles = listOf(UserRole.USER)))

    @Test
    @GameRule("GR-PRES-13")
    fun `a session of a crashed replica is pruned, and the player it kept online goes offline once`() {
        val a = Node()
        val b = Node()

        a.presence.connected("s1", principal(7L))
        a.crash()

        b.presence.sweep()
        b.presence.sweep()

        verify(b.games, times(1)).playerWentOffline(7L)
        assertThat(redisTemplate.hasKey("presence:online:7")).isFalse()
        assertThat(b.replica.deadReplicas()).describedAs("struck off once empty").isEmpty()
    }

    @Test
    fun `the stand's ghost - a live session elsewhere keeps the player online through the prune, and closing it takes them offline`() {
        // EG-503: white played on replica 1, which was SIGKILLed, came back on
        // replica 2, then left for good. Black waited 80 s for a frame and a
        // forfeit that never came.
        val a = Node()
        val b = Node()

        a.presence.connected("s1", principal(7L))
        a.crash()
        b.presence.connected("s2", principal(7L))

        b.presence.sweep()

        verify(b.games, never()).playerWentOffline(7L)
        assertThat(b.online.isOnline(7L)).isTrue()

        b.presence.disconnected("s2")

        verify(b.games, times(1)).playerWentOffline(7L)
        assertThat(redisTemplate.hasKey("presence:online:7")).isFalse()
    }

    @Test
    fun `a revoked session's socket is closed by the next sweep of the replica that holds it, whichever handled the revoke`() {
        // EG-537: the revoke is one request to one replica; the device's socket
        // may sit on the other. Each replica closes its own, so no message has
        // to cross between them.
        val a = Node()
        val b = Node()

        a.presence.connected("on-a", principal(7L), "live")
        b.presence.connected("on-b", principal(7L), "revoked")
        b.presence.connected("guest-on-b", null)
        denylist.revoke("revoked")

        a.presence.sweep()
        b.presence.sweep()

        assertThat(a.toldRevoked()).isEmpty()
        assertThat(b.toldRevoked()).containsExactly("on-b")
    }

    @Test
    fun `a guest's session of a crashed replica is pruned too`() {
        val a = Node()
        val b = Node()

        a.presence.connected("guest", null)
        a.crash()

        b.presence.sweep()

        verify(b.viewers).leaveSession("guest")
        assertThat(b.replica.sessionsOf(a.replica.id)).isEmpty()
    }

    @Test
    fun `a replica whose mark lapsed while it lives never prunes itself`() {
        // A pause longer than the TTL, or Redis away for as long: every mark
        // lapses at once. The sweep refreshes this replica's own first.
        val a = Node()

        a.presence.connected("s1", principal(7L))
        a.crash()

        a.presence.sweep()

        verify(a.games, never()).playerWentOffline(anyLong())
        assertThat(a.online.isOnline(7L)).isTrue()
    }

    @Test
    fun `a live replica the other pruned gets its sessions back, and its players come back online`() {
        val a = Node()
        val b = Node()

        a.presence.connected("s1", principal(7L))
        clearInvocations(a.games)
        a.crash()
        b.presence.sweep()

        verify(b.games).playerWentOffline(7L)
        assertThat(b.online.isOnline(7L)).isFalse()

        a.presence.sweep()

        verify(a.games, times(1)).playerCameOnline(7L)
        assertThat(b.online.isOnline(7L)).isTrue()
        assertThat(b.replica.sessionsOf(a.replica.id)).containsEntry("s1", 7L)

        a.presence.sweep()

        verify(a.games, times(1)).playerCameOnline(7L)
    }

    @Test
    fun `two replicas pruning the same crash at once take the player offline exactly once`() {
        // ShedLock would not make the sweep run once per period (EG-530), so
        // it is not locked at all: the Lua call that removes a session reports
        // the last one to exactly one caller.
        val pool = Executors.newFixedThreadPool(2)

        try {
            repeat(50) { round ->
                val userId = 100L + round
                val dead = Node()
                val b = Node()
                val c = Node()

                dead.presence.connected("s$round", principal(userId))
                dead.crash()

                val barrier = CyclicBarrier(2)

                listOf(b, c)
                    .map { node ->
                        pool.submit {
                            barrier.await()
                            node.presence.sweep()
                        }
                    }.forEach { it.get() }

                val calls = listOf(b, c).sumOf { node -> wentOffline(node, userId) }

                assertThat(calls).describedAs("round %d", round).isEqualTo(1)
            }
        } finally {
            pool.shutdownNow()
            pool.awaitTermination(5, TimeUnit.SECONDS)
        }
    }

    @Test
    fun `a player whose window could not be armed costs the other players nothing`() {
        val a = Node()
        val b = Node()

        a.presence.connected("s7", principal(7L))
        a.presence.connected("s8", principal(8L))
        a.crash()
        willThrow(IllegalStateException("broker down")).given(b.games).playerWentOffline(7L)

        b.presence.sweep()

        verify(b.games).playerWentOffline(8L)
        assertThat(b.online.isOnline(8L)).isFalse()
        // The removal was done and cannot be taken back: the session is closed
        // all the same, and the dead replica struck off in the same sweep.
        assertThat(b.replica.sessionsOf(a.replica.id)).isEmpty()
        assertThat(b.replica.deadReplicas()).isEmpty()
    }

    @Test
    fun `the prune stamps last seen at the crashed replica's last refresh, not at the prune`() {
        val a = Node()

        a.presence.connected("s1", principal(7L))
        clock.advance(Duration.ofSeconds(5))
        a.replica.refresh()
        val lastAlive = clock.instant()

        a.crash()
        clock.advance(Duration.ofSeconds(40))
        val b = Node()

        b.presence.sweep()

        verify(repository).stamp(7L, lastAlive)
    }

    @Test
    fun `a disconnect whose handling failed half-way is finished by the reconciliation`() {
        // EG-509: with the broker down, the first push in the disconnect
        // handler threw and markOffline never ran, leaving a ghost on a live
        // replica that no prune of the dead would ever touch.
        val b = Node()

        b.presence.connected("s1", principal(7L))
        willThrow(IllegalStateException("broker down")).given(b.spectators).leaveSession("s1")

        assertThatThrownBy { b.presence.disconnected("s1") }

        verify(b.games, never()).playerWentOffline(7L)

        org.mockito.Mockito.reset(b.spectators)
        b.presence.sweep()

        verify(b.games, times(1)).playerWentOffline(7L)
        assertThat(b.replica.sessionsOf(b.replica.id)).isEmpty()
    }

    @Test
    fun `a session this replica holds is left alone by its reconciliation`() {
        val b = Node()

        b.presence.connected("s1", principal(7L))
        clearInvocations(b.games)

        b.presence.sweep()

        verify(b.games, never()).playerWentOffline(anyLong())
        verify(b.games, never()).playerCameOnline(anyLong())
        assertThat(b.online.isOnline(7L)).isTrue()
    }

    @Test
    fun `members from before EG-504 are swept after the transition, and the player they kept online goes offline`() {
        val b = Node()

        redisTemplate.opsForSet().add("presence:online:7", "old-session")

        b.presence.sweep()

        verify(b.games, never()).playerWentOffline(7L)

        // Twelve hours on, by a replica up long enough for any older one to
        // be gone.
        clock.advance(Duration.ofHours(12))
        b.presence.sweep()

        verify(b.games, times(1)).playerWentOffline(7L)
        assertThat(redisTemplate.hasKey("presence:online:7")).isFalse()
    }

    @Test
    fun `a player who connects is announced once, a second tab not at all`() {
        val b = Node()
        given(b.viewers.leaveSession("s1")).willReturn(emptyList())

        b.presence.connected("s1", principal(7L))
        b.presence.connected("s2", principal(7L))

        verify(b.games, times(1)).playerCameOnline(7L)
    }

    // ---- what review found (EG-504) -------------------------------------------------

    @Test
    fun `a CONNECTED handled after its own DISCONNECT holds nothing`() {
        // In relay mode the CONNECTED event is published on the outbound
        // thread, and the socket can close on its own thread meanwhile. Held
        // again after its close, the session would keep its player online for
        // the replica's lifetime, the reconciliation writing it back each time.
        val b = Node()

        b.presence.disconnected("s1")
        b.presence.connected("s1", principal(7L))
        b.presence.sweep()

        verify(b.games, never()).playerCameOnline(anyLong())
        assertThat(b.online.isOnline(7L)).isFalse()
        assertThat(b.replica.sessionsOf(b.replica.id)).isEmpty()
    }

    @Test
    fun `a departure whose windows could not be armed is armed by a later sweep`() {
        // The Redis half of the departure cannot be taken back: with the
        // database away for a moment, the player was gone and nothing would
        // ever forfeit them.
        val b = Node()

        b.presence.connected("s1", principal(7L))
        willThrow(IllegalStateException("database away")).willDoNothing().given(b.games).playerWentOffline(7L)

        b.presence.disconnected("s1")

        verify(b.games, times(1)).playerWentOffline(7L)

        clock.advance(Duration.ofSeconds(31))
        b.presence.sweep()

        verify(b.games, times(2)).playerWentOffline(7L)

        clock.advance(Duration.ofSeconds(31))
        b.presence.sweep()

        verify(b.games, times(2)).playerWentOffline(7L)
    }

    @Test
    fun `a departure retried after the player came back arms nothing`() {
        val b = Node()

        b.presence.connected("s1", principal(7L))
        willThrow(IllegalStateException("database away")).given(b.games).playerWentOffline(7L)
        b.presence.disconnected("s1")
        b.presence.connected("s2", principal(7L))

        clock.advance(Duration.ofSeconds(31))
        b.presence.sweep()

        verify(b.games, times(1)).playerWentOffline(7L)
    }

    @Test
    fun `a departure is not retried while its first attempt may still be running`() {
        val b = Node()

        b.presence.connected("s1", principal(7L))
        willThrow(IllegalStateException("database away")).willDoNothing().given(b.games).playerWentOffline(7L)
        b.presence.disconnected("s1")

        clock.advance(Duration.ofSeconds(5))
        b.presence.sweep()

        verify(b.games, times(1)).playerWentOffline(7L)
    }

    @Test
    fun `a guest's disconnect reads one index entry, not the whole index`() {
        val b = Node()

        b.presence.connected("guest", null)
        b.presence.disconnected("guest")

        verify(b.replica, never()).sessionsOf(anyString())
        assertThat(b.replica.sessionsOf(b.replica.id)).isEmpty()
    }

    private fun wentOffline(
        node: Node,
        userId: Long,
    ): Int =
        mockingDetails(node.games).invocations.count {
            it.method.name == "playerWentOffline" && it.arguments[0] == userId
        }
}
