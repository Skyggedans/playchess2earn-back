package com.playchess2earn.chess.player

import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.game.PlayingSeatRow
import com.playchess2earn.chess.player.dto.PlayersPresenceDto
import com.playchess2earn.chess.presence.OnlinePresenceService
import com.playchess2earn.chess.presence.PresenceProperties
import com.playchess2earn.chess.settings.UserSettings
import com.playchess2earn.chess.settings.UserSettingsRepository
import com.playchess2earn.chess.shared.privacy.AudiencePolicy
import com.playchess2earn.chess.shared.web.pushesOver
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.data.redis.core.HashOperations
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.messaging.simp.SimpMessagingTemplate
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

/**
 * What the public presence topic is allowed to carry, and how often it says
 * anything at all.
 *
 * The failure mode here is a privacy leak, and the tempting "fix" — broadcast
 * everything and filter on the client — publishes the data to anyone holding a
 * socket. The asymmetry is therefore pinned from both sides: a FRIENDS-only
 * account's ONLINE must never reach the topic, and their PLAYING must, because
 * `/topic/games/live` already publishes it.
 */
class PlayerPresenceBroadcasterTest {
    private val gameRepository = mock(GameRepository::class.java)
    private val presenceService = mock(OnlinePresenceService::class.java)
    private val userSettingsRepository = mock(UserSettingsRepository::class.java)
    private val socket = mock(SimpMessagingTemplate::class.java)
    private val redis = mock(StringRedisTemplate::class.java)

    @Suppress("UNCHECKED_CAST")
    private val hash = mock(HashOperations::class.java) as HashOperations<String, String, String>

    private val clock = Clock.fixed(Instant.parse("2026-08-23T12:00:00Z"), ZoneOffset.UTC)

    private var snapshot: Map<String, String> = emptyMap()

    @BeforeEach
    fun stubQuietWorld() {
        given(redis.opsForHash<String, String>()).willReturn(hash)
        given(hash.entries(anyString())).willAnswer { snapshot }
        given(gameRepository.findPlayingSeats(nn(any()))).willReturn(emptyList())
        given(presenceService.onlineUserIds()).willReturn(emptySet())
        given(presenceService.activeUserIds(nn(any()))).willReturn(emptySet())
        given(userSettingsRepository.findByUserIdIn(nn(any()))).willReturn(emptyList())
    }

    @Test
    fun `a friends-only account's online never reaches the public topic`() {
        given(presenceService.onlineUserIds()).willReturn(setOf(7L))
        given(presenceService.activeUserIds(nn(any()))).willReturn(setOf(7L))
        given(userSettingsRepository.findByUserIdIn(nn(any())))
            .willReturn(listOf(settings(7, AudiencePolicy.FRIENDS)))

        broadcaster().publish()

        verify(socket, never()).convertAndSend(anyString(), nn(any(Any::class.java)))
    }

    @Test
    fun `the same account's playing does, because it is already public`() {
        given(gameRepository.findPlayingSeats(nn(any()))).willReturn(listOf(seat(7, "g1")))
        given(userSettingsRepository.findByUserIdIn(nn(any())))
            .willReturn(listOf(settings(7, AudiencePolicy.FRIENDS)))

        broadcaster().publish()

        assertThat(published().changes).singleElement().satisfies({
            assertThat(it.userId).isEqualTo(7L)
            assertThat(it.presence).isEqualTo(PlayerPresence.PLAYING)
            assertThat(it.gameId).isEqualTo("g1")
        })
    }

    @Test
    fun `an account that shares its presence is published, online or idle`() {
        given(presenceService.onlineUserIds()).willReturn(setOf(7L, 8L))
        given(presenceService.activeUserIds(nn(any()))).willReturn(setOf(7L))
        given(userSettingsRepository.findByUserIdIn(nn(any())))
            .willReturn(listOf(settings(7, AudiencePolicy.EVERYONE), settings(8, AudiencePolicy.EVERYONE)))

        broadcaster().publish()

        assertThat(published().changes)
            .extracting({ it.userId }, { it.presence })
            .containsExactlyInAnyOrder(
                org.assertj.core.groups.Tuple.tuple(7L, PlayerPresence.ONLINE),
                org.assertj.core.groups.Tuple.tuple(8L, PlayerPresence.IDLE),
            )
    }

    @Test
    fun `a tick with nothing new sends nothing at all`() {
        snapshot = mapOf("7" to "P:g1")
        given(gameRepository.findPlayingSeats(nn(any()))).willReturn(listOf(seat(7, "g1")))

        broadcaster().publish()

        verify(socket, never()).convertAndSend(anyString(), nn(any(Any::class.java)))
    }

    @Test
    fun `a player who has left is published as offline once`() {
        snapshot = mapOf("7" to "O")

        broadcaster().publish()

        assertThat(published().changes).singleElement().satisfies({
            assertThat(it.userId).isEqualTo(7L)
            assertThat(it.presence).isEqualTo(PlayerPresence.OFFLINE)
        })
    }

    @Test
    fun `moving from online to playing is a change`() {
        snapshot = mapOf("7" to "O")
        given(gameRepository.findPlayingSeats(nn(any()))).willReturn(listOf(seat(7, "g1")))

        broadcaster().publish()

        assertThat(published().changes.single().presence).isEqualTo(PlayerPresence.PLAYING)
    }

    @Test
    fun `the sweep trims activity it can no longer use`() {
        broadcaster().publish()

        verify(presenceService).trimActivityBefore(Instant.parse("2026-08-22T12:00:00Z"))
    }

    // ---------------------------------------------------------------- fixtures

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private fun broadcaster() =
        PlayerPresenceBroadcaster(
            gameRepository,
            presenceService,
            userSettingsRepository,
            PresenceProperties(),
            redis,
            pushesOver(socket),
            clock,
        )

    private fun published(): PlayersPresenceDto {
        val payload = ArgumentCaptor.forClass(Any::class.java)

        verify(socket).convertAndSend(
            org.mockito.ArgumentMatchers.eq(PlayerPresenceBroadcaster.TOPIC_PLAYERS_PRESENCE),
            nn(payload.capture()),
        )

        return payload.value as PlayersPresenceDto
    }

    private fun seat(id: Long, board: String) =
        object : PlayingSeatRow {
            override val userId = id
            override val gameId = board
        }

    private fun settings(userId: Long, visibility: AudiencePolicy) =
        UserSettings(userId = userId, onlineVisibility = visibility)
}
