package com.playchess2earn.chess.shared.web

import com.playchess2earn.chess.MutableClock
import com.playchess2earn.chess.RedisTest
import com.playchess2earn.chess.game.GamePresenceService
import com.playchess2earn.chess.game.GameTableService
import com.playchess2earn.chess.game.GameViewerCountService
import com.playchess2earn.chess.game.TableSeats
import com.playchess2earn.chess.presence.OnlinePresenceService
import com.playchess2earn.chess.presence.UserPresenceRepository
import com.playchess2earn.chess.shared.replica.Replica
import com.playchess2earn.chess.shared.replica.ReplicaProperties
import com.playchess2earn.chess.shared.security.UserPrincipal
import com.playchess2earn.chess.spectator.SpectatorPresenceService
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.doCallRealMethod
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.spy
import org.springframework.context.ApplicationEventPublisher
import java.time.Duration
import java.time.Instant

/**
 * The audience of a board or an arena chat, after a replica crashed (EG-504).
 *
 * A board's spectators (`spectators:game:{id}`) and every room's headcount
 * (`viewers:room:{room}`) have the root the players' presence had: an entry
 * leaves only when its replica handles the DISCONNECT. A crash's spectators
 * were credited sponsor watch-mission minutes -- money, capped only per day
 * -- and its viewers inflated the reach a sponsor sees, `peakViewers` among
 * it, which only ever grows. A TTL on the keys did not help: every new viewer
 * of the board or room refreshed it, ghosts included.
 *
 * The real services on one Redis; each [Node] is one replica.
 */
class AudiencePresenceTest : RedisTest() {
    private val clock = MutableClock(Instant.parse("2026-10-06T12:00:00Z"))
    private val repository = mock(UserPresenceRepository::class.java)
    private val gameTables = mock(GameTableService::class.java)

    init {
        given(gameTables.seatsOf(GAME))
            .willReturn(TableSeats(gameId = GAME, whiteNickname = "w", blackNickname = "b", recordable = true, isWaiting = false))
    }

    private inner class Node {
        val replica = Replica(redisTemplate, ReplicaProperties(), clock)
        val sessions = StompSessions()
        val online = OnlinePresenceService(redisTemplate, repository, replica, clock)
        val games: GamePresenceService = mock(GamePresenceService::class.java)
        val viewers: GameViewerCountService = spy(GameViewerCountService(redisTemplate))
        val spectators =
            SpectatorPresenceService(gameTables, viewers, mock(ApplicationEventPublisher::class.java), redisTemplate)
        val presence = SessionPresence(replica, sessions, online, games, spectators, viewers, mock(RevokedSockets::class.java), clock)

        init {
            replica.refresh()
        }

        fun crash() {
            redisTemplate.delete(Replica.markKey(replica.id))
        }

        /** Opens [sessionId] and subscribes it to the board's audience and, with [chat], to the arena chat. */
        fun watch(
            sessionId: String,
            principal: UserPrincipal?,
            chat: Boolean = false,
        ) {
            presence.connected(sessionId, principal)
            presence.joinAudience(sessionId, "sub-board", BOARD)

            if (chat) presence.joinAudience(sessionId, "sub-chat", CHAT)
        }
    }

    private fun principal(id: Long) =
        UserPrincipal(User(id = id, email = "u$id@example.com", nickname = "u$id", roles = listOf(UserRole.USER)))

    private fun seated(nickname: String) =
        UserPrincipal(User(id = nickname.hashCode().toLong(), email = "$nickname@example.com", nickname = nickname, roles = listOf(UserRole.USER)))

    /** What the watch-mission sampler, the headcount and the arena's reach read. */
    private fun watchers(node: Node) = node.spectators.watchersOf(listOf(GAME))

    private fun boardCount(node: Node) = node.viewers.count(GameViewerCountService.gameRoom(GAME))

    private fun chatCount(node: Node) = node.viewers.count(GameViewerCountService.tournamentRoom(ARENA))

    @Test
    fun `a crashed replica's spectator is no longer watching once pruned - no mission minutes, no headcount`() {
        val a = Node()
        val b = Node()

        a.watch("s1", principal(7L))
        b.watch("s2", principal(8L))
        a.crash()

        b.presence.sweep()

        assertThat(watchers(b)).containsExactly(8L)
        assertThat(boardCount(b)).isEqualTo(1)
        assertThat(b.spectators.snapshot(GAME).map { it.userId }).containsExactly(8L)
    }

    @Test
    fun `the two players at a board are not among the people watching it`() {
        // The board page subscribes to the audience topic for everybody who
        // opens it, the players included, so a game nobody had come to watch
        // read "2 watching" -- on the board, and on the watch hub (EG-721).
        val b = Node()

        b.watch("white", seated("w"))
        b.watch("black", seated("b"))

        assertThat(boardCount(b)).isZero()

        b.watch("guest", null)
        b.watch("fan", principal(9L))

        assertThat(boardCount(b)).isEqualTo(2)

        b.presence.disconnected("white")

        assertThat(boardCount(b)).isEqualTo(2)
    }

    @Test
    fun `an arena chat's headcount loses a crashed replica's guests`() {
        val a = Node()
        val b = Node()

        a.watch("guest", null, chat = true)
        a.crash()

        b.presence.sweep()

        assertThat(chatCount(b)).isZero()
        assertThat(boardCount(b)).isZero()
    }

    @Test
    fun `a subscription handled after its own disconnect counts nobody`() {
        // SUBSCRIBE is handled on its own pool, DISCONNECT where it happens:
        // a quick close overtakes the subscribe, and the subscribe used to
        // write a viewer no disconnect would ever remove.
        val b = Node()

        b.presence.connected("s1", principal(7L))
        b.presence.disconnected("s1")

        b.presence.joinAudience("s1", "sub-board", BOARD)
        b.presence.joinAudience("s1", "sub-chat", CHAT)

        assertThat(watchers(b)).isEmpty()
        assertThat(boardCount(b)).isZero()
        assertThat(chatCount(b)).isZero()
    }

    @Test
    fun `an audience left behind by a disconnect that failed half-way is cleared by the reconciliation`() {
        val b = Node()

        b.watch("s1", principal(7L), chat = true)
        doThrow(IllegalStateException("redis blip")).doCallRealMethod().`when`(b.viewers).leaveSession("s1")

        assertThatThrownBy { b.presence.disconnected("s1") }

        assertThat(boardCount(b)).isEqualTo(1)

        b.presence.sweep()

        assertThat(boardCount(b)).isZero()
        assertThat(chatCount(b)).isZero()
        assertThat(watchers(b)).isEmpty()
    }

    @Test
    fun `a live replica the other pruned gets its audience back`() {
        val a = Node()
        val b = Node()

        a.watch("s1", principal(7L), chat = true)
        a.watch("guest", null, chat = true)
        a.crash()
        b.presence.sweep()

        assertThat(boardCount(b)).isZero()

        a.presence.sweep()

        assertThat(watchers(b)).containsExactly(7L)
        assertThat(boardCount(b)).isEqualTo(2)
        assertThat(chatCount(b)).isEqualTo(2)
    }

    @Test
    fun `a replica whose mark lapsed writes its whole audience back, even what a half-done prune left indexed`() {
        // The other replica found the mark gone, closed the session's audience
        // (not a Lua step), and was refused the member and the index entry by
        // the mark coming back. Nothing looked missing to the reconciliation.
        val a = Node()

        a.watch("s1", principal(7L), chat = true)
        a.crash()
        a.spectators.leaveSession("s1")
        a.viewers.leaveSession("s1")

        a.presence.sweep()

        assertThat(watchers(a)).containsExactly(7L)
        assertThat(boardCount(a)).isEqualTo(1)
        assertThat(chatCount(a)).isEqualTo(1)
    }

    @Test
    fun `a subscription that was left is not brought back`() {
        val a = Node()
        val b = Node()

        a.watch("s1", principal(7L), chat = true)
        a.presence.leftAudience("s1", "sub-board")
        a.crash()
        b.presence.sweep()

        a.presence.sweep()

        assertThat(boardCount(b)).isZero()
        assertThat(watchers(b)).isEmpty()
        assertThat(chatCount(b)).isEqualTo(1)
    }

    @Test
    fun `a viewer arriving no longer keeps an older ghost alive`() {
        // Every join used to refresh the room's six-hour TTL, so a ghost lived
        // as long as anyone else kept coming. Left alone, a key from before
        // EG-504 lapses; a key of this version has no TTL, and the sweep is
        // what clears it.
        val b = Node()
        val room = "viewers:room:${GameViewerCountService.gameRoom(GAME)}"

        redisTemplate.opsForSet().add(room, "ghost:sub-1")
        redisTemplate.expire(room, Duration.ofHours(1))

        b.watch("s1", principal(7L))

        assertThat(redisTemplate.getExpire(room)).isBetween(1L, 3_600L)

        redisTemplate.delete(room)
        b.watch("s2", principal(8L))

        assertThat(redisTemplate.getExpire(room)).isEqualTo(-1L)
        assertThat(redisTemplate.getExpire("spectators:game:$GAME")).isEqualTo(-1L)
        assertThat(redisTemplate.getExpire("viewers:session:s2")).isEqualTo(-1L)
        assertThat(redisTemplate.getExpire("spectators:session:s2")).isEqualTo(-1L)
    }

    private companion object {
        const val GAME = "g1"
        const val ARENA = "t1"
        const val BOARD = "/topic/game/$GAME/spectators"
        const val CHAT = "/topic/tournament/$ARENA/chat"
    }
}
