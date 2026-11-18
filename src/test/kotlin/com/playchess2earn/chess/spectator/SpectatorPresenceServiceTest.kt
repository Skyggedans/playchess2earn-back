package com.playchess2earn.chess.spectator

import com.playchess2earn.chess.game.GameTableService
import com.playchess2earn.chess.game.GameViewerCountService
import com.playchess2earn.chess.game.TableSeats
import com.playchess2earn.chess.shared.event.StompSendEvent
import com.playchess2earn.chess.spectator.dto.StompGameAudienceDto
import com.playchess2earn.chess.shared.security.UserPrincipal
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.redis.core.HashOperations
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.data.redis.core.SetOperations


/**
 * The named spectator list. Redis is faked with plain maps so join runs against
 * evolving state; what is worth pinning is that an open table -- which has no
 * `games` row at all -- registers its viewers, and that the player sitting at it
 * is still recognised as a player rather than counted among the people watching
 * him.
 */
class SpectatorPresenceServiceTest {
    @Suppress("UNCHECKED_CAST")
    private val redisTemplate = mock(RedisTemplate::class.java) as RedisTemplate<String, Any>

    @Suppress("UNCHECKED_CAST")
    private val hashOps = mock(HashOperations::class.java) as HashOperations<String, String, Any>

    @Suppress("UNCHECKED_CAST")
    private val setOps = mock(SetOperations::class.java) as SetOperations<String, Any>

    private val gameTableService = mock(GameTableService::class.java)
    private val viewerCounts = mock(GameViewerCountService::class.java)
    private val eventPublisher = mock(ApplicationEventPublisher::class.java)

    /** key -> field -> value. */
    private val hashes = mutableMapOf<String, MutableMap<String, Any>>()

    private fun <T> nn(value: T?): T = value as T

    private fun service(): SpectatorPresenceService {
        given(redisTemplate.opsForHash<String, Any>()).willReturn(hashOps)
        given(redisTemplate.opsForSet()).willReturn(setOps)

        given(hashOps.put(anyString(), nn(any()), nn(any()))).willAnswer { inv ->
            hashes.getOrPut(inv.getArgument(0)) { mutableMapOf() }[inv.getArgument(1)] =
                inv.getArgument(2)
            null
        }
        given(hashOps.values(anyString())).willAnswer { inv ->
            hashes[inv.getArgument<String>(0)]?.values?.toList() ?: emptyList<Any>()
        }

        return SpectatorPresenceService(gameTableService, viewerCounts, eventPublisher, redisTemplate)
    }

    private fun principal(
        nickname: String,
        id: Long,
        rating: Int = 1500,
        title: String? = null,
    ) = UserPrincipal(
        User(
            id = id,
            email = "$nickname@x",
            nickname = nickname,
            roles = listOf(UserRole.USER),
            rating = rating,
            title = title,
        ),
    )

    private fun openTable() = TableSeats(
        gameId = "g1",
        whiteNickname = "host",
        blackNickname = null,
        recordable = true,
        isWaiting = true,
    )

    private fun broadcast(): StompSendEvent {
        val captor = ArgumentCaptor.forClass(StompSendEvent::class.java)

        verify(eventPublisher).publishEvent(captor.capture())

        return captor.value
    }

    @Test
    fun `a viewer of an open table is registered and broadcast`() {
        given(gameTableService.seatsOf("g1")).willReturn(openTable())

        service().join("g1", "sess-1", "sub-1", principal("watcher", 7))

        assertThat(hashes["spectators:game:g1"]).hasSize(1)

        val event = broadcast()

        assertThat(event.destination).isEqualTo("/topic/game/g1/spectators")
        assertThat((event.payload as StompGameAudienceDto).spectators).hasSize(1)
    }

    @Test
    fun `the player seated at an open table does not watch himself`() {
        given(gameTableService.seatsOf("g1")).willReturn(openTable())

        val service = service()

        service.join("g1", "sess-1", "sub-1", principal("host", 1))

        // Stored -- his socket still has to be cleaned up on disconnect -- but
        // filtered out of everything that reports who is watching.
        assertThat(hashes["spectators:game:g1"]).hasSize(1)
        assertThat(service.snapshot("g1")).isEmpty()
        assertThat(service.watchersOf(listOf("g1"))).isEmpty()
    }

    @Test
    fun `a table that is neither a game nor an open lobby is ignored`() {
        given(gameTableService.seatsOf("nope")).willReturn(null)

        service().join("nope", "sess-1", "sub-1", principal("watcher", 7))

        assertThat(hashes).isEmpty()
        verify(eventPublisher, never()).publishEvent(nn(any<StompSendEvent>()))
    }

    @Test
    fun `a viewer with no session is ignored`() {
        service().join("g1", null, "sub-1", principal("watcher", 7))

        assertThat(hashes).isEmpty()
        verify(gameTableService, never()).seatsOf(anyString())
    }

    @Test
    fun `the audience counts the guests the named list cannot hold`() {
        given(viewerCounts.count(GameViewerCountService.gameRoom("g1"))).willReturn(7)
        given(gameTableService.seatsOf("g1")).willReturn(openTable())

        val service = service()
        service.join("g1", "s1", "sub1", principal("watcher", 2L))

        val audience = service.audience("g1")

        // One account watching, seven people watching. Reporting only the first
        // is how a board with an audience reads as empty.
        assertThat(audience.spectators).hasSize(1)
        assertThat(audience.viewers).isEqualTo(7)
    }

    @Test
    fun `re-announcing an audience needs nobody to have joined`() {
        given(viewerCounts.count(GameViewerCountService.gameRoom("g1"))).willReturn(3)

        val service = service()
        service.publishAudience("g1")

        // The path a guest arriving takes: no named viewer, and still a frame,
        // because the headcount changed and nothing else would say so.
        val event = broadcast()
        val frame = event.payload as StompGameAudienceDto
        assertThat(frame.viewers).isEqualTo(3)
        assertThat(frame.spectators).isEmpty()
    }

    @Test
    fun `each spectator carries the badge the rest of the app shows beside his rating`() {
        given(gameTableService.seatsOf("g1")).willReturn(openTable())

        val service = service()

        service.join("g1", "s1", "sub1", principal("verified", 2L, rating = 1600, title = "WFM"))
        service.join("g1", "s2", "sub2", principal("strong", 3L, rating = 2350))
        service.join("g1", "s3", "sub3", principal("casual", 4L, rating = 1400))

        val titles = service.snapshot("g1").associate { it.nickname to it.title }

        // A verified title wins, the rating tier stands in for an account
        // without one, and below CM there is no badge at all.
        assertThat(titles).containsExactlyInAnyOrderEntriesOf(
            mapOf("verified" to "WFM", "strong" to "IM", "casual" to null),
        )
    }

    @Test
    fun `a presence stored before titles existed still earns the tier its rating does`() {
        hashes["spectators:game:g1"] = mutableMapOf(
            "s1:sub1" to SpectatorPresence(
                userId = 5L,
                nickname = "old",
                rating = 2550,
                avatarUrl = null,
                isPlayer = false,
            ),
        )

        assertThat(service().snapshot("g1").single().title).isEqualTo("GM")
    }
}
