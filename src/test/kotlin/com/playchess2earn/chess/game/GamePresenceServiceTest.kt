package com.playchess2earn.chess.game

import com.playchess2earn.chess.GameRule
import com.playchess2earn.chess.game.dto.StompGamePresenceDto
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.event.StompSendEvent
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.redis.core.HashOperations
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.data.redis.core.ZSetOperations
import java.math.BigDecimal
import java.time.Duration

/**
 * Maps "this user's last session dropped" onto the games they are playing. The
 * Redis layout is faked with a plain map so the arm/disarm sequence runs on
 * evolving state, the way the scheduler will see it.
 */
class GamePresenceServiceTest {
    private val gameRepository = mock(GameRepository::class.java)
    private val eventPublisher = mock(ApplicationEventPublisher::class.java)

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

    private fun game(id: String) =
        Game(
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
                    whitePlayer = user(1L),
                    blackPlayer = user(2L),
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
        )
    }

    private fun playing(vararg games: Game) {
        given(
            gameRepository.findAllByLobbyWhitePlayerIdOrLobbyBlackPlayerIdAndStatusInOrderByUpdatedAtDesc(
                anyLong(),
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
    fun `clearing a game drops both its state and its deadline`() {
        playing(game("g1"))
        val service = service()
        service.playerWentOffline(1L)

        service.clear("g1")

        assertThat(service.offlineDeadlines("g1")).isEmpty()
        assertThat(zSet).isEmpty()
    }
}
