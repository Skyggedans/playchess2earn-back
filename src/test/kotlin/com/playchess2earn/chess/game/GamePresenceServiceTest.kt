package com.playchess2earn.chess.game

import com.playchess2earn.chess.GameRule
import com.playchess2earn.chess.game.dto.StompGamePresenceDto
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.presence.OnlinePresenceService
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.config.JacksonMapper
import com.playchess2earn.chess.shared.event.StompSendEvent
import com.playchess2earn.chess.shared.maintenance.MaintenanceStatePort
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.ArgumentMatchers.eq
import org.mockito.BDDMockito.given
import org.mockito.BDDMockito.willThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.redis.core.HashOperations
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.data.redis.core.ZSetOperations
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant

/**
 * Maps "this user's last session dropped" onto the games they are playing. The
 * Redis layout is faked with a plain map so the arm/disarm sequence runs on
 * evolving state, the way the scheduler will see it.
 */
class GamePresenceServiceTest {
    private val gameRepository = mock(GameRepository::class.java)
    private val eventPublisher = mock(ApplicationEventPublisher::class.java)
    private val maintenanceState = mock(MaintenanceStatePort::class.java)
    private val onlinePresenceService = mock(OnlinePresenceService::class.java)
    private val captureLapses = mock(GameCaptureLapses::class.java)

    @Suppress("UNCHECKED_CAST")
    private val redisTemplate = mock(RedisTemplate::class.java) as RedisTemplate<String, Any>

    @Suppress("UNCHECKED_CAST")
    private val hashOps = mock(HashOperations::class.java) as HashOperations<String, String, Any>

    @Suppress("UNCHECKED_CAST")
    private val zSetOps = mock(ZSetOperations::class.java) as ZSetOperations<String, Any>

    /** gameKey -> (side name -> deadline as stored). */
    private val hashes = mutableMapOf<String, MutableMap<String, Any>>()
    private val zSet = mutableMapOf<Any, Double>()

    private fun <T> nn(value: T?): T = value as T

    private fun user(id: Long) = User(id = id, email = "u$id@example.com", nickname = "u$id", roles = listOf(UserRole.USER))

    private fun game(
        id: String,
        white: Long = 1L,
        black: Long = 2L,
    ) = Game(
        id = id,
        lobby =
            LobbyGame(
                id = id,
                bet = BigDecimal("10"),
                timeLimit = GameTimeLimit.LIMITED,
                time = 180_000,
                variant = GameVariant.CLASSIC,
                recordable = true,
                side = GameSideSelection.RANDOM,
                creatorNickname = "u1",
                type = GameType.PUBLIC,
                creator = user(1L),
                whitePlayer = user(white),
                blackPlayer = user(black),
            ),
        allMoves = emptyList(),
        timeLimit = GameTimeLimit.LIMITED,
        status = GameStatus.PROGRESS,
    )

    private fun service(
        enabled: Boolean = true,
        grace: Duration = Duration.ofSeconds(60),
    ): GamePresenceService {
        given(redisTemplate.opsForHash<String, Any>()).willReturn(hashOps)
        given(redisTemplate.opsForZSet()).willReturn(zSetOps)

        given(hashOps.put(anyString(), anyString(), nn(any()))).willAnswer { inv ->
            hashes.getOrPut(inv.getArgument(0)) { mutableMapOf() }[inv.getArgument(1)] = inv.getArgument(2)
            null
        }
        given(hashOps.delete(anyString(), nn(any()))).willAnswer { inv ->
            val removed = hashes[inv.getArgument<String>(0)]?.remove(inv.getArgument<Any>(1) as String)

            if (removed == null) 0L else 1L
        }
        given(hashOps.entries(anyString())).willAnswer { inv ->
            hashes[inv.getArgument<String>(0)]?.toMap() ?: emptyMap<String, Any>()
        }
        given(zSetOps.add(anyString(), nn(any()), nn(any(Double::class.java)))).willAnswer { inv ->
            zSet[inv.getArgument<Any>(1)] = inv.getArgument(2)
            true
        }
        given(zSetOps.remove(anyString(), nn(any()))).willAnswer { inv ->
            if (zSet.remove(inv.getArgument<Any>(1)) == null) 0L else 1L
        }
        given(redisTemplate.delete(anyString())).willAnswer { inv ->
            hashes.remove(inv.getArgument<String>(0)) != null
        }

        return GamePresenceService(
            gameRepository = gameRepository,
            redisTemplate = redisTemplate,
            eventPublisher = eventPublisher,
            properties = GameDisconnectProperties(grace = grace, enabled = enabled),
            maintenanceState = maintenanceState,
            onlinePresenceService = onlinePresenceService,
            captureLapses = captureLapses,
        )
    }

    private fun playing(vararg games: Game) {
        given(
            gameRepository.findAllOfPlayer(
                anyLong(),
                nn(any()),
            ),
        ).willReturn(games.toList())
    }

    private fun publishedFrames(): List<StompGamePresenceDto> {
        val event = ArgumentCaptor.forClass(StompSendEvent::class.java)
        verify(eventPublisher, org.mockito.Mockito.atLeastOnce()).publishEvent(nn(event.capture()))

        return event.allValues.mapNotNull { it.payload as? StompGamePresenceDto }
    }

    @Test
    @GameRule("GR-PRES-01")
    fun `arms a grace window in every live game the player is in`() {
        playing(game("g1"), game("g2"))
        val service = service(grace = Duration.ofSeconds(30))
        val before = System.currentTimeMillis()

        service.playerWentOffline(1L)

        assertThat(service.offlineDeadlines("g1").keys).containsExactly(GameSide.WHITE)
        assertThat(service.offlineDeadlines("g1")[GameSide.WHITE])
            .isBetween(before + 29_000, before + 31_000)
        assertThat(zSet.keys).containsExactlyInAnyOrder("g1", "g2")
    }

    @Test
    fun `records the side the player actually plays`() {
        playing(game("g1"))
        val service = service()

        service.playerWentOffline(2L)

        assertThat(service.offlineDeadlines("g1").keys).containsExactly(GameSide.BLACK)
    }

    @Test
    @GameRule("GR-PRES-02")
    fun `disarms the window when the player comes back`() {
        playing(game("g1"))
        val service = service()
        service.playerWentOffline(1L)

        service.playerCameOnline(1L)

        assertThat(service.offlineDeadlines("g1")).isEmpty()
        assertThat(zSet).isEmpty()
    }

    @Test
    fun `keeps the other side's window armed when only one returns`() {
        playing(game("g1"))
        val service = service()
        service.playerWentOffline(1L)
        service.playerWentOffline(2L)

        service.playerCameOnline(1L)

        assertThat(service.offlineDeadlines("g1").keys).containsExactly(GameSide.BLACK)
        assertThat(zSet.keys).containsExactly("g1")
    }

    @Test
    fun `tells the table who is missing and when they forfeit`() {
        playing(game("g1"))
        val service = service()

        service.playerWentOffline(1L)

        val frame = publishedFrames().last()
        assertThat(frame.id).isEqualTo("g1")
        assertThat(frame.whiteOnline).isFalse()
        assertThat(frame.blackOnline).isTrue()
        assertThat(frame.forfeitDeadline).isNotNull()
    }

    @Test
    fun `reports a whole table once everyone is back`() {
        playing(game("g1"))
        val service = service()
        service.playerWentOffline(1L)

        service.playerCameOnline(1L)

        val frame = publishedFrames().last()
        assertThat(frame.whiteOnline).isTrue()
        assertThat(frame.blackOnline).isTrue()
        assertThat(frame.forfeitDeadline).isNull()
    }

    @Test
    fun `does nothing at all when disconnect forfeits are switched off`() {
        playing(game("g1"))
        val service = service(enabled = false)

        service.playerWentOffline(1L)

        assertThat(hashes).isEmpty()
        assertThat(zSet).isEmpty()
        verify(eventPublisher, never()).publishEvent(nn(any(StompSendEvent::class.java)))
    }

    @Test
    fun `behind the maintenance wall a grace window stands still`() {
        // White went offline 61 s ago with a 60 s window, so by the clock it
        // ran out a second ago -- but the wall has been up for 25 s of it
        // (EG-505). Nobody can come back to a board behind the wall: what was
        // left of the window runs after it.
        val armedAt = System.currentTimeMillis() - 61_000
        hashes["game_disconnect:g1"] = mutableMapOf("WHITE" to (armedAt + 60_000).toString())
        given(maintenanceState.downtimeBetween(nn(any()), nn(any()))).willReturn(Duration.ofSeconds(25))
        val service = service()

        assertThat(service.offlineDeadlines("g1")).containsEntry(GameSide.WHITE, armedAt + 60_000 + 25_000)
        verify(maintenanceState).downtimeBetween(nn(eq(Instant.ofEpochMilli(armedAt))), nn(any()))
    }

    @Test
    fun `the table is told the forfeit moved with the wall`() {
        val armedAt = System.currentTimeMillis() - 61_000
        hashes["game_disconnect:g1"] = mutableMapOf("WHITE" to (armedAt + 60_000).toString())
        given(maintenanceState.downtimeBetween(nn(any()), nn(any()))).willReturn(Duration.ofSeconds(25))
        val service = service()

        service.publishSnapshot("g1")

        assertThat(publishedFrames().last().forfeitDeadline).isEqualTo(armedAt + 60_000 + 25_000)
    }

    @Test
    fun `the sweep is told to come back for a window the wall put back`() {
        val service = service()

        service.sweepAgainAt("g1", 1_234L)

        assertThat(zSet).containsEntry("g1", 1_234.0)
    }

    @Test
    fun `clearing a game drops both its state and its deadline`() {
        playing(game("g1"))
        val service = service()
        service.playerWentOffline(1L)

        service.clear("g1")

        assertThat(service.offlineDeadlines("g1")).isEmpty()
        assertThat(zSet).isEmpty()
    }

    // ---- the capture lapses the table sees (GR-PRES-17) ---------------------------

    @Test
    fun `the presence frame carries each side's capture deadline`() {
        given(captureLapses.deadlines("g1")).willReturn(mapOf(GameSide.WHITE to 5_000L))
        val service = service()

        val snapshot = service.snapshot("g1")

        assertThat(snapshot.whiteCaptureDeadline).isEqualTo(5_000L)
        assertThat(snapshot.blackCaptureDeadline).isNull()
        // Serialised as the push is: a bare ObjectMapper reads no
        // @param:JsonProperty and would write the Kotlin names.
        assertThat(JacksonMapper().mapper().writeValueAsString(snapshot))
            .contains("\"wcd\":5000")
            .doesNotContain("bcd")
    }

    @Test
    fun `a capture lapse is no disconnect`() {
        given(captureLapses.deadlines("g1")).willReturn(mapOf(GameSide.BLACK to 5_000L))
        val service = service()

        val snapshot = service.snapshot("g1")

        assertThat(snapshot.blackOnline).isTrue()
        assertThat(snapshot.forfeitDeadline).isNull()
        assertThat(snapshot.blackCaptureDeadline).isEqualTo(5_000L)
    }

    @Test
    fun `dropping a game's disconnect bookkeeping leaves its capture lapses running`() {
        val service = service()

        service.clear("g1")

        verifyNoInteractions(captureLapses)
    }

    @Test
    fun `a capture change is pushed to the table quietly`() {
        willThrow(IllegalStateException("broker down")).given(eventPublisher).publishEvent(nn(any(StompSendEvent::class.java)))
        val service = service()

        service.publishQuietly("g1")

        verify(eventPublisher).publishEvent(nn(any(StompSendEvent::class.java)))
    }

    // ---- a push that fails costs nobody their window (EG-504) ---------------------

    @Test
    fun `a push that fails costs no other game its window`() {
        // With the broker down a push throws where it is made (EG-509). A
        // window armed after the push of the game before it was lost with it:
        // the player was gone, and nothing would ever forfeit them.
        playing(game("g1"), game("g2"))
        willThrow(IllegalStateException("broker down")).given(eventPublisher).publishEvent(nn(any(StompSendEvent::class.java)))
        val service = service()

        service.playerWentOffline(1L)

        assertThat(service.offlineDeadlines("g1").keys).containsExactly(GameSide.WHITE)
        assertThat(service.offlineDeadlines("g2").keys).containsExactly(GameSide.WHITE)
        assertThat(zSet.keys).containsExactlyInAnyOrder("g1", "g2")
        verify(eventPublisher, org.mockito.Mockito.times(2)).publishEvent(nn(any(StompSendEvent::class.java)))
    }

    @Test
    fun `a push that fails costs no other game its return`() {
        playing(game("g1"), game("g2"))
        val service = service()
        service.playerWentOffline(1L)
        willThrow(IllegalStateException("broker down")).given(eventPublisher).publishEvent(nn(any(StompSendEvent::class.java)))

        service.playerCameOnline(1L)

        assertThat(service.offlineDeadlines("g1")).isEmpty()
        assertThat(service.offlineDeadlines("g2")).isEmpty()
        assertThat(zSet).isEmpty()
    }

    // ---- the forfeit's last look (EG-504) -----------------------------------------

    @Test
    fun `a player connected again by the time their window is judged stands it down`() {
        playing(game("g1"))
        val service = service()
        service.playerWentOffline(1L)
        given(onlinePresenceService.isOnline(1L)).willReturn(true)

        assertThat(service.cameBack(game("g1"), GameSide.WHITE)).isTrue()

        assertThat(service.offlineDeadlines("g1")).isEmpty()
        assertThat(zSet).isEmpty()
        assertThat(publishedFrames().last().whiteOnline).isTrue()
    }

    @Test
    fun `a player still away keeps their window`() {
        playing(game("g1"))
        val service = service()
        service.playerWentOffline(1L)

        assertThat(service.cameBack(game("g1"), GameSide.WHITE)).isFalse()

        assertThat(service.offlineDeadlines("g1").keys).containsExactly(GameSide.WHITE)
    }

    @Test
    fun `the seat asked about is this round's, not the creator's`() {
        // Seats swap every round of a series (EG-501): white of round 2 is
        // the player who was black in round 1.
        val swapped = game("g1", white = 2L, black = 1L)
        given(onlinePresenceService.isOnline(2L)).willReturn(true)
        val service = service()

        assertThat(service.cameBack(swapped, GameSide.WHITE)).isTrue()
        assertThat(service.cameBack(swapped, GameSide.BLACK)).isFalse()
    }
}
